package graphql.execution;


import com.google.common.collect.ImmutableList;
import graphql.Directives;
import graphql.EngineRunningState;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExecutionResultImpl;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphQLUnusualConfiguration;
import graphql.GraphQLException;
import graphql.Internal;
import graphql.Profiler;
import graphql.execution.directives.OperationDirectivesResolver;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.execution.incremental.IncrementalCallState;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.dataloader.DataLoaderDispatchingContextKeys;
import graphql.execution.instrumentation.dataloader.ExhaustedDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.dataloader.PerLevelDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.reactive.ReactiveSupport;
import graphql.extensions.ExtensionsBuilder;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.NodeUtil;
import graphql.language.OperationDefinition;
import graphql.language.VariableDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.impl.SchemaUtil;
import graphql.util.FpKit;
import org.jspecify.annotations.NonNull;
import org.reactivestreams.Publisher;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static graphql.Directives.EXPERIMENTAL_DISABLE_ERROR_PROPAGATION_DIRECTIVE_DEFINITION;
import static graphql.execution.ExecutionContextBuilder.newExecutionContextBuilder;
import static graphql.execution.ExecutionStepInfo.newExecutionStepInfo;
import static graphql.execution.ExecutionStrategyParameters.newParameters;
import static graphql.execution.instrumentation.SimpleInstrumentationContext.nonNullCtx;
import static graphql.execution.instrumentation.dataloader.EmptyDataLoaderRegistryInstance.EMPTY_DATALOADER_REGISTRY;
import static java.util.concurrent.CompletableFuture.completedFuture;

@Internal
public class Execution {
    private final OperationDirectivesResolver operationDirectivesResolver = new OperationDirectivesResolver();
    private final ExecutionStrategy queryStrategy;
    private final ExecutionStrategy mutationStrategy;
    private final ExecutionStrategy subscriptionStrategy;
    private final Instrumentation instrumentation;
    private final ValueUnboxer valueUnboxer;
    private final boolean doNotAutomaticallyDispatchDataLoader;


    public Execution(ExecutionStrategy queryStrategy,
                     ExecutionStrategy mutationStrategy,
                     ExecutionStrategy subscriptionStrategy,
                     Instrumentation instrumentation,
                     ValueUnboxer valueUnboxer,
                     boolean doNotAutomaticallyDispatchDataLoader) {
        this.queryStrategy = queryStrategy != null ? queryStrategy : new AsyncExecutionStrategy();
        this.mutationStrategy = mutationStrategy != null ? mutationStrategy : new AsyncSerialExecutionStrategy();
        this.subscriptionStrategy = subscriptionStrategy != null ? subscriptionStrategy : new AsyncExecutionStrategy();
        this.instrumentation = instrumentation;
        this.valueUnboxer = valueUnboxer;
        this.doNotAutomaticallyDispatchDataLoader = doNotAutomaticallyDispatchDataLoader;
    }

    public CompletableFuture<ExecutionResult> execute(Document document, GraphQLSchema graphQLSchema, ExecutionId executionId, ExecutionInput executionInput, InstrumentationState instrumentationState, EngineRunningState engineRunningState, Profiler profiler) {
        return execute(new DocumentPlan(document, graphQLSchema), executionId, executionInput, instrumentationState, engineRunningState, profiler);
    }

    public CompletableFuture<ExecutionResult> execute(DocumentPlan documentPlan, ExecutionId executionId, ExecutionInput executionInput, InstrumentationState instrumentationState, EngineRunningState engineRunningState, Profiler profiler) {
        Document document = documentPlan.getDocument();
        GraphQLSchema graphQLSchema = documentPlan.getSchema();
        OperationPlan operationPlan;
        CoercedVariables coercedVariables;
        Supplier<NormalizedVariables> normalizedVariableValues;
        try {
            operationPlan = documentPlan.getOperation(executionInput.getOperationName());
            coercedVariables = coerceVariableValues(graphQLSchema, executionInput, operationPlan.getOperationDefinition());
            normalizedVariableValues = normalizedVariableValues(graphQLSchema, executionInput, operationPlan.getOperationDefinition());
        } catch (RuntimeException rte) {
            if (rte instanceof GraphQLError) {
                return completedFuture(new ExecutionResultImpl((GraphQLError) rte));
            }
            throw rte;
        }

        // before we get started - did they ask us to cancel?
        AbortExecutionException abortExecutionException = engineRunningState.ifCancelledMakeException();
        if (abortExecutionException != null) {
            return completedFuture(abortExecutionException.toExecutionResult());
        }

        boolean propagateErrorsOnNonNullContractFailure = propagateErrorsOnNonNullContractFailure(operationPlan.getOperationDefinition().getDirectives());

        GraphQLContext graphQLContext = executionInput.getGraphQLContext();
        Locale locale = executionInput.getLocale();

        ResponseMapFactory responseMapFactory = GraphQL.unusualConfiguration(graphQLContext)
                .responseMapFactory().getOr(ResponseMapFactory.DEFAULT);

        // the execution context memoizes this
        Supplier<Map<OperationDefinition, ImmutableList<QueryAppliedDirective>>> operationDirectives = () ->
                operationDirectivesResolver.resolveDirectives(document, graphQLSchema, coercedVariables, graphQLContext, locale);

        ExecutionContext executionContext = newExecutionContextBuilder()
                .instrumentation(instrumentation)
                .instrumentationState(instrumentationState)
                .executionId(executionId)
                .graphQLSchema(graphQLSchema)
                .queryStrategy(queryStrategy)
                .mutationStrategy(mutationStrategy)
                .subscriptionStrategy(subscriptionStrategy)
                .context(executionInput.getContext())
                .graphQLContext(graphQLContext)
                .localContext(executionInput.getLocalContext())
                .root(executionInput.getRoot())
                .fragmentsByName(operationPlan.getFragmentsByName())
                .coercedVariables(coercedVariables)
                .normalizedVariableValues(normalizedVariableValues)
                .document(document)
                .operationDefinition(operationPlan.getOperationDefinition())
                .executionPlan(operationPlan.getExecutionPlan(coercedVariables))
                .operationDirectives(operationDirectives)
                .dataLoaderRegistry(executionInput.getDataLoaderRegistry())
                .locale(locale)
                .valueUnboxer(valueUnboxer)
                .responseMapFactory(responseMapFactory)
                .executionInput(executionInput)
                .propagapropagateErrorsOnNonNullContractFailureeErrors(propagateErrorsOnNonNullContractFailure)
                .engineRunningState(engineRunningState)
                .profiler(profiler)
                .build();

        executionContext.getGraphQLContext().putResultNodesInfo(executionContext.getResultNodesInfo());

        // When partial results on cancel is enabled, store the cancellation future in the context
        // so that Async.Many#await(GraphQLContext) can race against it
        if (graphQLContext.getBoolean(GraphQLUnusualConfiguration.CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL)) {
            graphQLContext.put(GraphQLUnusualConfiguration.CancellationConfig.CANCELLATION_FUTURE_KEY,
                    executionInput.getCancellationFuture());
        }

        InstrumentationExecutionParameters parameters = new InstrumentationExecutionParameters(
                executionInput, graphQLSchema
        );
        executionContext = instrumentation.instrumentExecutionContext(executionContext, parameters, instrumentationState);
        return executeOperation(executionContext, executionInput.getRoot(), executionContext.getOperationDefinition());
    }

    private static @NonNull CoercedVariables coerceVariableValues(GraphQLSchema graphQLSchema, ExecutionInput executionInput, OperationDefinition operationDefinition) {
        RawVariables inputVariables = executionInput.getRawVariables();
        List<VariableDefinition> variableDefinitions = operationDefinition.getVariableDefinitions();
        if (variableDefinitions.isEmpty()) {
            return CoercedVariables.emptyVariables();
        }
        return ValuesResolver.coerceVariableValues(graphQLSchema, variableDefinitions, inputVariables, executionInput.getGraphQLContext(), executionInput.getLocale());
    }

    private static @NonNull Supplier<NormalizedVariables> normalizedVariableValues(GraphQLSchema graphQLSchema, ExecutionInput executionInput, OperationDefinition operationDefinition) {
        Supplier<NormalizedVariables> normalizedVariableValues;
        RawVariables inputVariables = executionInput.getRawVariables();
        List<VariableDefinition> variableDefinitions = operationDefinition.getVariableDefinitions();

        normalizedVariableValues = FpKit.intraThreadMemoize(() ->
                ValuesResolver.getNormalizedVariableValues(graphQLSchema,
                        variableDefinitions,
                        inputVariables,
                        executionInput.getGraphQLContext(), executionInput.getLocale()));
        return normalizedVariableValues;
    }


    private CompletableFuture<ExecutionResult> executeOperation(ExecutionContext executionContext, Object root, OperationDefinition operationDefinition) {

        GraphQLContext graphQLContext = executionContext.getGraphQLContext();
        graphQLContext.addExtensionsBuilderIfAbsent();

        InstrumentationExecuteOperationParameters instrumentationParams = new InstrumentationExecuteOperationParameters(executionContext);
        InstrumentationContext<ExecutionResult> executeOperationCtx = nonNullCtx(instrumentation.beginExecuteOperation(instrumentationParams, executionContext.getInstrumentationState()));

        OperationDefinition.Operation operation = operationDefinition.getOperation();
        GraphQLObjectType operationRootType;
        executionContext.getProfiler().operationDefinition(operationDefinition);
        try {
            operationRootType = SchemaUtil.getOperationRootType(executionContext.getGraphQLSchema(), operationDefinition);
        } catch (RuntimeException rte) {
            if (rte instanceof GraphQLError) {
                ExecutionResult executionResult = new ExecutionResultImpl(Collections.singletonList((GraphQLError) rte));
                CompletableFuture<ExecutionResult> resultCompletableFuture = completedFuture(executionResult);

                executeOperationCtx.onDispatched();
                executeOperationCtx.onCompleted(executionResult, rte);
                return resultCompletableFuture;
            }
            throw rte;
        }

        MergedSelectionSet fields = executionContext.getExecutionPlan().collectRootFields(executionContext, operationRootType, operationDefinition.getSelectionSet());

        ResultPath path = ResultPath.rootPath();
        ExecutionStepInfo executionStepInfo = newExecutionStepInfo().type(operationRootType).path(path).build();
        NonNullableFieldValidator nonNullableFieldValidator = new NonNullableFieldValidator(executionContext);

        ExecutionStrategyParameters parameters = newParameters()
                .executionStepInfo(executionStepInfo)
                .source(root)
                .localContext(executionContext.getLocalContext())
                .fields(fields)
                .nonNullFieldValidator(nonNullableFieldValidator)
                .path(path)
                .build();


        CompletableFuture<ExecutionResult> result;
        try {
            ExecutionStrategy executionStrategy = executionContext.getStrategy(operation);
            DataLoaderDispatchStrategy dataLoaderDispatchStrategy = createDataLoaderDispatchStrategy(executionContext, executionStrategy);
            executionContext.setDataLoaderDispatcherStrategy(dataLoaderDispatchStrategy);
            executionContext.getResultNodesInfo().startCountingApart();
            result = executionStrategy.execute(executionContext, parameters);
        } catch (NonNullableFieldWasNullException e) {
            // this means it was non-null types all the way from an offending non-null type
            // up to the root object type and there was a null value somewhere.
            //
            // The spec says we should return null for the data in this case
            //
            // https://spec.graphql.org/October2021/#sec-Handling-Field-Errors
            //
            result = completedFuture(new ExecutionResultImpl(null, executionContext.getErrors()));
        } finally {
            executionContext.getResultNodesInfo().stopCountingApart();
        }

        // note this happens NOW - not when the result completes
        executeOperationCtx.onDispatched();

        // fill out extensions if we have them
        result = andThen(result, er -> mergeExtensionsBuilderIfPresent(er, graphQLContext));

        if (executeOperationCtx != SimpleInstrumentationContext.<ExecutionResult>noOp()) {
            result = result.whenComplete(executeOperationCtx::onCompleted);
        }
        return andThen(result, er -> incrementalSupport(executionContext, er));
    }

    /**
     * The same as {@link CompletableFuture#thenApply(Function)} but without another future if the result is there already.  A derived class,
     * which a custom strategy can return, may do more than that.
     */
    private static CompletableFuture<ExecutionResult> andThen(CompletableFuture<ExecutionResult> result, UnaryOperator<ExecutionResult> next) {
        if (!Async.isPlainValue(result)) {
            return result.thenApply(next);
        }
        ExecutionResult current = result.join();
        try {
            ExecutionResult changed = next.apply(current);
            return changed == current ? result : completedFuture(changed);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(Async.asCompletionException(e));
        }
    }

    /*
     * Adds the deferred publisher if it's needed at the end of the query.  This is also a good time for the deferred code to start running
     */
    private ExecutionResult incrementalSupport(ExecutionContext executionContext, ExecutionResult er) {
        if (executionContext.hasIncrementalCalls()) {
            IncrementalCallState incrementalCallState = executionContext.getIncrementalCallState();
            InstrumentationReactiveResultsParameters parameters = new InstrumentationReactiveResultsParameters(executionContext, InstrumentationReactiveResultsParameters.ResultType.DEFER);
            InstrumentationContext<Void> ctx = nonNullCtx(executionContext.getInstrumentation().beginReactiveResults(parameters, executionContext.getInstrumentationState()));

            // we start the rest of the query now to maximize throughput.  We have the initial important results,
            // and now we can start the rest of the calls as early as possible (even before someone subscribes)
            Publisher<DelayedIncrementalPartialResult> publisher = incrementalCallState.startDeferredCalls();
            ctx.onDispatched();

            //
            // wrap this Publisher into one that can call us back when the publishing is done either in error or successful
            publisher = ReactiveSupport.whenPublisherFinishes(publisher, throwable -> ctx.onCompleted(null, throwable));

            return IncrementalExecutionResultImpl.fromExecutionResult(er)
                    // "hasNext" can, in theory, be "false" when all the incremental items are delivered in the
                    // first response payload. However, the current implementation will never result in this.
                    // The behaviour might change if we decide to make optimizations in the future.
                    .hasNext(true)
                    .incrementalItemPublisher(publisher)
                    .build();
        }
        return er;
    }

    private DataLoaderDispatchStrategy createDataLoaderDispatchStrategy(ExecutionContext executionContext, ExecutionStrategy executionStrategy) {
        if (executionContext.getDataLoaderRegistry() == EMPTY_DATALOADER_REGISTRY || doNotAutomaticallyDispatchDataLoader) {
            return DataLoaderDispatchStrategy.NO_OP;
        }
        if (executionContext.getGraphQLContext().getBoolean(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_EXHAUSTED_DISPATCHING, false)) {
            if (executionContext.getGraphQLContext().getBoolean(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING, false)) {
                throw new GraphQLException("enabling data loader chaining and exhausted dispatching at the same time ambiguous");
            }
            return new ExhaustedDataLoaderDispatchStrategy(executionContext);
        }
        return new PerLevelDataLoaderDispatchStrategy(executionContext);
    }


    private ExecutionResult mergeExtensionsBuilderIfPresent(ExecutionResult executionResult, GraphQLContext graphQLContext) {
        if (graphQLContext.hasUnusedExtensionsBuilder() && executionResult.getExtensions() == null) {
            return executionResult;
        }
        Object builder = graphQLContext.get(ExtensionsBuilder.class);
        if (builder instanceof ExtensionsBuilder) {
            ExtensionsBuilder extensionsBuilder = (ExtensionsBuilder) builder;
            Map<Object, Object> currentExtensions = executionResult.getExtensions();
            if (currentExtensions != null) {
                extensionsBuilder.addValues(currentExtensions);
            }
            executionResult = extensionsBuilder.setExtensions(executionResult);
        }
        return executionResult;
    }

    private boolean propagateErrorsOnNonNullContractFailure(List<Directive> directives) {
        boolean jvmWideEnabled = Directives.isExperimentalDisableErrorPropagationDirectiveEnabled();
        if (!jvmWideEnabled) {
            return true;
        }
        Directive foundDirective = NodeUtil.findNodeByName(directives, EXPERIMENTAL_DISABLE_ERROR_PROPAGATION_DIRECTIVE_DEFINITION.getName());
        return foundDirective == null;
    }
}

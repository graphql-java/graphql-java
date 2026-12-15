package graphql.execution;

import graphql.EngineRunningState;
import graphql.Internal;
import graphql.execution.directives.QueryDirectives;
import graphql.execution.directives.QueryDirectivesImpl;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.reactive.ReactiveSupport;
import graphql.normalized.ExecutableNormalizedField;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.DataFetchingFieldSelectionSetImpl;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.LightDataFetcher;
import graphql.util.FpKit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;
import static graphql.schema.DataFetchingEnvironmentImpl.newDataFetchingEnvironment;

@Internal
@NullMarked
public final class FieldFetching {
    private FieldFetching() {
    }

    public static DataFetchingEnvironment createEnvironment(ExecutionStrategy strategy, GraphQLFieldDefinition fieldDef, ExecutionContext executionContext, ExecutionStrategyParameters parameters) {
        MergedField field = assertNotNull(parameters.getField(), "Field execution requires a merged field");
        GraphQLObjectType parentType = parameters.getExecutionStepInfo().getUnwrappedNonNullTypeAs();
        if (parameters.getFields() instanceof PlannedSelectionSet) {
            return newDataFetchingEnvironment(executionContext)
                    .source(parameters.getSource())
                    .localContext(parameters.getLocalContext())
                    .fieldDefinition(fieldDef)
                    .mergedField(field)
                    .fieldType(fieldDef.getType())
                    .parentType(parentType)
                    .plannedEnvironment(new PlannedEnvironment(strategy, executionContext, fieldDef, parameters))
                    .alternativeCallContext(parameters.getAlternativeCallContext())
                    .level(parameters.getPath().getLevel())
                    .build();
        }
        Supplier<ExecutionStepInfo> executionStepInfo = FpKit.intraThreadMemoize(
                () -> strategy.createExecutionStepInfo(executionContext, parameters, fieldDef, parentType));

        Supplier<Map<String, @Nullable Object>> argumentValues = () -> executionStepInfo.get().getArguments();

        Supplier<ExecutableNormalizedField> normalizedFieldSupplier = strategy.getNormalizedField(executionContext, parameters, executionStepInfo);

        // DataFetchingFieldSelectionSet and QueryDirectives is a supplier of sorts - eg a lazy pattern
        DataFetchingFieldSelectionSet fieldCollector = DataFetchingFieldSelectionSetImpl.newCollector(executionContext.getGraphQLSchema(), fieldDef.getType(), normalizedFieldSupplier);
        QueryDirectives queryDirectives = new QueryDirectivesImpl(field,
                executionContext.getGraphQLSchema(),
                executionContext.getCoercedVariables(),
                executionContext.getNormalizedVariables(),
                executionContext.getGraphQLContext(),
                executionContext.getLocale());

        return newDataFetchingEnvironment(executionContext)
                .source(parameters.getSource())
                .localContext(parameters.getLocalContext())
                .arguments(argumentValues)
                .fieldDefinition(fieldDef)
                .mergedField(parameters.getField())
                .fieldType(fieldDef.getType())
                .executionStepInfo(executionStepInfo)
                .parentType(parentType)
                .selectionSet(fieldCollector)
                .queryDirectives(queryDirectives)
                .alternativeCallContext(parameters.getAlternativeCallContext())
                .level(parameters.getPath().getLevel())
                .build();
    }

    public static @Nullable Object invoke(ExecutionContext executionContext, ExecutionStrategyParameters parameters, GraphQLFieldDefinition fieldDef, Supplier<DataFetchingEnvironment> dataFetchingEnvironment, DataFetcher<?> originalDataFetcher, DataFetcher<?> dataFetcher) {
        try {
            // Coerce arguments before invoking user code, even when the fetcher never reads them.
            if (!fieldDef.getArguments().isEmpty()) {
                dataFetchingEnvironment.get().getArguments();
            }
            Object fetchedValueRaw;
            if (dataFetcher instanceof LightDataFetcher) {
                fetchedValueRaw = ((LightDataFetcher<?>) dataFetcher).get(fieldDef, parameters.getSource(), dataFetchingEnvironment);
            } else {
                fetchedValueRaw = dataFetcher.get(dataFetchingEnvironment.get());
            }
            executionContext.getProfiler().fieldFetched(fetchedValueRaw, originalDataFetcher, dataFetcher, parameters.getPath(), fieldDef, parameters.getExecutionStepInfo().getType());
            return Async.toCompletableFutureOrMaterializedObject(fetchedValueRaw);
        } catch (Exception e) {
            return Async.exceptionallyCompletedFuture(e);
        }
    }

    public static @Nullable Object handleFetchedValue(ExecutionStrategy strategy, ExecutionContext executionContext, ExecutionStrategyParameters parameters,
                                               Supplier<DataFetchingEnvironment> dataFetchingEnvironment,
                                               FieldFetchingInstrumentationContext fetchCtx, @Nullable Object fetchedObject) {
        // if it's a subscription, leave any reactive objects alone
        if (!executionContext.isSubscriptionOperation()) {
            // possible convert reactive objects into CompletableFutures
            fetchedObject = ReactiveSupport.fetchedObject(fetchedObject);
        }
        if (!(fetchedObject instanceof CompletableFuture)) {
            fetchCtx.onCompleted(fetchedObject, null);
            return strategy.unboxPossibleDataFetcherResult(executionContext, parameters, fetchedObject);
        }
        @SuppressWarnings("unchecked")
        CompletableFuture<@Nullable Object> fetchedValue = (CompletableFuture<@Nullable Object>) fetchedObject;
        EngineRunningState engineRunningState = executionContext.getEngineRunningState();

        CompletableFuture<CompletableFuture<@Nullable Object>> handleCF = engineRunningState.handle(fetchedValue, (result, exception) -> {
            // because we added an artificial CF, we need to unwrap the exception
            Throwable possibleWrappedException = engineRunningState.possibleCancellation(exception);

            if (possibleWrappedException == null) {
                fetchCtx.onCompleted(result, null);
                return fetchedValue;
            }
            return strategy.handleFetchingException(dataFetchingEnvironment.get(), parameters, possibleWrappedException).thenApply(handledResult -> {
                fetchCtx.onExceptionHandled(handledResult);
                fetchCtx.onCompleted(result, exception);
                return handledResult;
            });
        });
        CompletableFuture<@Nullable Object> rawResultCF = engineRunningState.compose(handleCF, Function.identity());
        return rawResultCF
                .thenApply(result -> strategy.unboxPossibleDataFetcherResult(executionContext, parameters, result));
    }

    public static boolean incrementAndCheckMaxNodesExceeded(ExecutionContext executionContext) {
        int resultNodesCount = executionContext.getResultNodesInfo().incrementAndGetResultNodesCount();
        Integer maxNodes = executionContext.getGraphQLContext().getMaxResultNodes();
        if (maxNodes == null || resultNodesCount <= maxNodes) {
            return false;
        }
        executionContext.getResultNodesInfo().maxResultNodesExceeded();
        return true;
    }
}

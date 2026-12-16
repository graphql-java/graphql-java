package graphql.execution;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import graphql.EngineRunningState;
import graphql.ExecutionInput;
import graphql.ExperimentalApi;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.Profiler;
import graphql.PublicApi;
import graphql.collect.ImmutableMapWithNullValues;
import graphql.execution.directives.OperationDirectivesResolver;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.execution.incremental.IncrementalCallState;
import graphql.execution.instrumentation.FieldCallbacks;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.language.Document;
import graphql.language.FragmentDefinition;
import graphql.language.OperationDefinition;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.schema.GraphQLSchema;
import graphql.util.FpKit;
import graphql.util.LockKit;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static graphql.normalized.ExecutableNormalizedOperationFactory.Options;
import static graphql.normalized.ExecutableNormalizedOperationFactory.createExecutableNormalizedOperation;

@SuppressWarnings("TypeParameterUnusedInFormals")
@PublicApi
@NullMarked
public class ExecutionContext {

    private final GraphQLSchema graphQLSchema;
    private final ExecutionId executionId;
    private final InstrumentationState instrumentationState;
    private final ExecutionStrategy queryStrategy;
    private final ExecutionStrategy mutationStrategy;
    private final ExecutionStrategy subscriptionStrategy;
    private final ImmutableMap<String, FragmentDefinition> fragmentsByName;
    private final OperationDefinition operationDefinition;
    private final Document document;
    private final CoercedVariables coercedVariables;
    private final Supplier<NormalizedVariables> normalizedVariables;
    private final Object root;
    private final @Nullable Object context;
    private final GraphQLContext graphQLContext;
    private final @Nullable Object localContext;
    private final Instrumentation instrumentation;
    private final DataLoaderRegistry dataLoaderRegistry;
    private final Locale locale;
    private final ValueUnboxer valueUnboxer;
    private final ResponseMapFactory responseMapFactory;

    private final ExecutionInput executionInput;
    private final boolean propagateErrorsOnNonNullContractFailure;

    // this is modified after creation so it needs to be volatile to ensure visibility across Threads, but nobody waits for it to change
    private static final AtomicReferenceFieldUpdater<ExecutionContext, DataLoaderDispatchStrategy> DISPATCHER_STRATEGY =
            AtomicReferenceFieldUpdater.newUpdater(ExecutionContext.class, DataLoaderDispatchStrategy.class, "dataLoaderDispatcherStrategy");
    private volatile DataLoaderDispatchStrategy dataLoaderDispatcherStrategy;

    private final ResultNodesInfo resultNodesInfo = new ResultNodesInfo();
    private final EngineRunningState engineRunningState;

    private final Supplier<Map<OperationDefinition, ImmutableList<QueryAppliedDirective>>> allOperationsDirectives;
    private final Profiler profiler;
    private final ExecutionPlan executionPlan;
    private final int fieldCallbacks;

    // Most requests need none of these, so they are made when somebody asks for them, by one thread while it holds the monitor of this object.
    // Making them does not block.
    private volatile @Nullable Errors errors;
    private volatile @Nullable Map<PlannedField, ImmutableMapWithNullValues<String, @Nullable Object>> argumentValues;
    private volatile @Nullable IncrementalCallState incrementalCallState;
    private volatile @Nullable Supplier<ExecutableNormalizedOperation> queryTree;
    private volatile @Nullable Supplier<Map<OperationDefinition, ImmutableList<QueryAppliedDirective>>> memoizedAllOperationsDirectives;
    private volatile @Nullable Supplier<Map<String, ImmutableList<QueryAppliedDirective>>> operationDirectives;

    ExecutionContext(ExecutionContextBuilder builder) {
        this.graphQLSchema = builder.graphQLSchema;
        this.executionId = builder.executionId;
        this.instrumentationState = builder.instrumentationState;
        this.queryStrategy = builder.queryStrategy;
        this.mutationStrategy = builder.mutationStrategy;
        this.subscriptionStrategy = builder.subscriptionStrategy;
        this.fragmentsByName = builder.fragmentsByName;
        this.coercedVariables = builder.coercedVariables;
        this.normalizedVariables = builder.normalizedVariables;
        this.document = builder.document;
        this.operationDefinition = builder.operationDefinition;
        this.context = builder.context;
        this.graphQLContext = builder.graphQLContext;
        this.root = builder.root;
        this.instrumentation = builder.instrumentation;
        this.dataLoaderRegistry = builder.dataLoaderRegistry;
        this.locale = builder.locale;
        this.valueUnboxer = builder.valueUnboxer;
        this.responseMapFactory = builder.responseMapFactory;
        if (!builder.errors.isEmpty()) {
            this.errors = new Errors(builder.errors);
        }
        this.localContext = builder.localContext;
        this.executionInput = builder.executionInput;
        this.dataLoaderDispatcherStrategy = builder.dataLoaderDispatcherStrategy;
        this.propagateErrorsOnNonNullContractFailure = builder.propagateErrorsOnNonNullContractFailure;
        this.engineRunningState = builder.engineRunningState;
        this.profiler = builder.profiler;
        // a context that is not made to execute anything may have been given no variables
        CoercedVariables planVariables = coercedVariables != null ? coercedVariables : CoercedVariables.emptyVariables();
        this.executionPlan = builder.executionPlan != null && builder.executionPlan.isFor(graphQLSchema, operationDefinition, fragmentsByName, planVariables)
                ? builder.executionPlan
                : new ExecutionPlan(graphQLSchema, operationDefinition, fragmentsByName, planVariables.toMap(), null);
        this.fieldCallbacks = instrumentation == null ? FieldCallbacks.ALL : FieldCallbacks.implementedBy(instrumentation);
        this.allOperationsDirectives = builder.allOperationsDirectives;
    }

    private Supplier<ExecutableNormalizedOperation> mkExecutableNormalizedOperation() {
        return FpKit.interThreadMemoize(() -> {
            Options options = Options.defaultOptions().graphQLContext(graphQLContext).locale(locale);
            return createExecutableNormalizedOperation(graphQLSchema, operationDefinition, fragmentsByName, coercedVariables, options);
        });
    }

    private Supplier<Map<String, ImmutableList<QueryAppliedDirective>>> mkOpDirectives() {
        return FpKit.interThreadMemoize(() -> {
            List<QueryAppliedDirective> list = getAllOperationDirectives().getOrDefault(operationDefinition, ImmutableList.of());
            return OperationDirectivesResolver.toAppliedDirectivesByName(list);
        });
    }

    public ExecutionId getExecutionId() {
        return executionId;
    }

    public ExecutionInput getExecutionInput() {
        return executionInput;
    }

    public InstrumentationState getInstrumentationState() {
        return instrumentationState;
    }

    public Instrumentation getInstrumentation() {
        return instrumentation;
    }

    public GraphQLSchema getGraphQLSchema() {
        return graphQLSchema;
    }

    public Map<String, FragmentDefinition> getFragmentsByName() {
        return fragmentsByName;
    }

    public Document getDocument() {
        return document;
    }

    public OperationDefinition getOperationDefinition() {
        return operationDefinition;
    }

    /**
     * @return the map of {@link QueryAppliedDirective}s by name that were on this executing operation
     */
    public Map<String, ImmutableList<QueryAppliedDirective>> getOperationDirectives() {
        Supplier<Map<String, ImmutableList<QueryAppliedDirective>>> directives = operationDirectives;
        if (directives == null) {
            synchronized (this) {
                directives = operationDirectives;
                if (directives == null) {
                    operationDirectives = directives = mkOpDirectives();
                }
            }
        }
        return directives.get();
    }

    /**
     * @return the map of all the  {@link QueryAppliedDirective}s that were on the {@link Document} including
     * {@link OperationDefinition}s that are not currently executing.
     */
    public Map<OperationDefinition, ImmutableList<QueryAppliedDirective>> getAllOperationDirectives() {
        Supplier<Map<OperationDefinition, ImmutableList<QueryAppliedDirective>>> directives = memoizedAllOperationsDirectives;
        if (directives == null) {
            synchronized (this) {
                directives = memoizedAllOperationsDirectives;
                if (directives == null) {
                    memoizedAllOperationsDirectives = directives = FpKit.interThreadMemoize(allOperationsDirectives);
                }
            }
        }
        return directives.get();
    }

    /**
     * Coerces the arguments of a field once per request.  Each field that is used has an entry, so this costs nothing for the rest of a document.
     *
     * @param field     the field
     * @param arguments its arguments, which must {@link PreparedArguments#dependOnlyOnVariables(GraphQLContext)}
     *
     * @return the argument values
     */
    ImmutableMapWithNullValues<String, @Nullable Object> getArgumentValues(PlannedField field, PreparedArguments arguments) {
        Map<PlannedField, ImmutableMapWithNullValues<String, @Nullable Object>> known = argumentValues;
        if (known == null) {
            synchronized (this) {
                known = argumentValues;
                if (known == null) {
                    argumentValues = known = new ConcurrentHashMap<>();
                }
            }
        }
        ImmutableMapWithNullValues<String, @Nullable Object> values = known.get(field);
        if (values == null) {
            // the values are immutable, so when several threads do this at once then at worst something is coerced again
            values = arguments.getValues(coercedVariables, graphQLContext, locale);
            known.put(field, values);
        }
        return values;
    }

    public CoercedVariables getCoercedVariables() {
        return coercedVariables;
    }

    /**
     * @return a supplier that will give out the operations variables in normalized form
     */
    public Supplier<NormalizedVariables> getNormalizedVariables() {
        return normalizedVariables;
    }

    /**
     * @param <T> for two
     *
     * @return the legacy context
     *
     * @deprecated use {@link #getGraphQLContext()} instead
     */
    @Deprecated(since = "2021-07-05")
    @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
    public @Nullable <T> T getContext() {
        return (T) context;
    }

    public GraphQLContext getGraphQLContext() {
        return graphQLContext;
    }

    @SuppressWarnings("unchecked")
    public @Nullable <T> T getLocalContext() {
        return (T) localContext;
    }

    @SuppressWarnings("unchecked")
    public <T> T getRoot() {
        return (T) root;
    }

    public @Nullable FragmentDefinition getFragment(String name) {
        return fragmentsByName.get(name);
    }

    public DataLoaderRegistry getDataLoaderRegistry() {
        return dataLoaderRegistry;
    }

    public Locale getLocale() {
        return locale;
    }

    public ValueUnboxer getValueUnboxer() {
        return valueUnboxer;
    }

    /**
     * @return true if the current operation should propagate errors in non-null positions
     * Propagating errors is the default. Error aware clients may opt in returning null in non-null positions
     * by using the `@experimental_disableErrorPropagation` directive.
     *
     * @see graphql.Directives#setExperimentalDisableErrorPropagationEnabled(boolean) to change the JVM wide default
     */
    @ExperimentalApi
    public boolean propagateErrorsOnNonNullContractFailure() {
        return propagateErrorsOnNonNullContractFailure;
    }

    /**
     * @return true if the current operation is a Query
     */
    public boolean isQueryOperation() {
        return isOpType(OperationDefinition.Operation.QUERY);
    }

    /**
     * @return true if the current operation is a Mutation
     */
    public boolean isMutationOperation() {
        return isOpType(OperationDefinition.Operation.MUTATION);
    }

    /**
     * @return true if the current operation is a Subscription
     */
    public boolean isSubscriptionOperation() {
        return isOpType(OperationDefinition.Operation.SUBSCRIPTION);
    }

    private boolean isOpType(OperationDefinition.Operation operation) {
        if (operationDefinition != null) {
            return operation.equals(operationDefinition.getOperation());
        }
        return false;
    }

    /**
     * This method will only put one error per field path.
     *
     * @param error     the error to add
     * @param fieldPath the field path to put it under
     */
    public void addError(GraphQLError error, ResultPath fieldPath) {
        errorsToAddTo().add(error, fieldPath);
    }

    /**
     * This method will allow you to add errors into the running execution context, without a check
     * for per field unique-ness
     *
     * @param error the error to add
     */
    public void addError(GraphQLError error) {
        errorsToAddTo().add(error);
    }

    /**
     * This method will allow you to add errors into the running execution context, without a check
     * for per field unique-ness
     *
     * @param errors the errors to add
     */
    public void addErrors(List<GraphQLError> errors) {
        if (errors.isEmpty()) {
            return;
        }
        errorsToAddTo().addAll(errors);
    }

    private Errors errorsToAddTo() {
        Errors errors = this.errors;
        if (errors == null) {
            synchronized (this) {
                errors = this.errors;
                if (errors == null) {
                    this.errors = errors = new Errors(ImmutableList.of());
                }
            }
        }
        return errors;
    }

    @Internal
    public ResponseMapFactory getResponseMapFactory() {
        return responseMapFactory;
    }

    /**
     * @return the total list of errors for this execution context
     */
    public List<GraphQLError> getErrors() {
        Errors errors = this.errors;
        return errors == null ? ImmutableList.of() : errors.toList();
    }

    public ExecutionStrategy getQueryStrategy() {
        return queryStrategy;
    }

    public ExecutionStrategy getMutationStrategy() {
        return mutationStrategy;
    }

    public ExecutionStrategy getSubscriptionStrategy() {
        return subscriptionStrategy;
    }

    public IncrementalCallState getIncrementalCallState() {
        IncrementalCallState state = incrementalCallState;
        if (state == null) {
            synchronized (this) {
                state = incrementalCallState;
                if (state == null) {
                    incrementalCallState = state = new IncrementalCallState();
                }
            }
        }
        return state;
    }

    /**
     * @return true if there are deferred calls, without making the state for them
     */
    @Internal
    boolean hasIncrementalCalls() {
        IncrementalCallState state = incrementalCallState;
        return state != null && state.getIncrementalCallsDetected();
    }

    public ExecutionStrategy getStrategy(OperationDefinition.Operation operation) {
        if (operation == OperationDefinition.Operation.MUTATION) {
            return getMutationStrategy();
        } else if (operation == OperationDefinition.Operation.SUBSCRIPTION) {
            return getSubscriptionStrategy();
        } else {
            return getQueryStrategy();
        }
    }

    public Supplier<ExecutableNormalizedOperation> getNormalizedQueryTree() {
        Supplier<ExecutableNormalizedOperation> queryTree = this.queryTree;
        if (queryTree == null) {
            synchronized (this) {
                queryTree = this.queryTree;
                if (queryTree == null) {
                    this.queryTree = queryTree = mkExecutableNormalizedOperation();
                }
            }
        }
        return queryTree;
    }

    @Internal
    public void setDataLoaderDispatcherStrategy(DataLoaderDispatchStrategy dataLoaderDispatcherStrategy) {
        DISPATCHER_STRATEGY.lazySet(this, dataLoaderDispatcherStrategy);
    }

    @Internal
    public DataLoaderDispatchStrategy getDataLoaderDispatcherStrategy() {
        return dataLoaderDispatcherStrategy;
    }

    /**
     * This helps you transform the current ExecutionContext object into another one by starting a builder with all
     * the current values and allows you to transform it how you want.
     *
     * @param builderConsumer the consumer code that will be given a builder to transform
     *
     * @return a new ExecutionContext object based on calling build on that builder
     */
    public ExecutionContext transform(Consumer<ExecutionContextBuilder> builderConsumer) {
        ExecutionContextBuilder builder = ExecutionContextBuilder.newExecutionContextBuilder(this);
        builderConsumer.accept(builder);
        return builder.build();
    }

    public ResultNodesInfo getResultNodesInfo() {
        return resultNodesInfo;
    }

    @Internal
    public boolean hasIncrementalSupport() {
        GraphQLContext graphqlContext = getGraphQLContext();
        return graphqlContext != null && graphqlContext.getBoolean(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT);
    }

    @Internal
    public EngineRunningState getEngineRunningState() {
        return engineRunningState;
    }

    @Internal
    @Nullable
    Throwable possibleCancellation(@Nullable Throwable currentThrowable) {
        return engineRunningState.possibleCancellation(currentThrowable);
    }


    @Internal
    public Profiler getProfiler() {
        return profiler;
    }

    /**
     * @param callbacks some of the constants in {@link FieldCallbacks}
     *
     * @return false if the instrumentation of this request ignores all of these, so there is no need to call it
     */
    @Internal
    boolean isObserved(int callbacks) {
        return (fieldCallbacks & callbacks) != 0;
    }

    @Internal
    ExecutionPlan getExecutionPlan() {
        return executionPlan;
    }

    @Internal
    void throwIfCancelled() throws AbortExecutionException {
        engineRunningState.throwIfCancelled();
    }

    /**
     * The errors of a request that has any.
     */
    private static final class Errors {
        // both are guarded by the lock
        private final List<GraphQLError> errors;
        private final Set<ResultPath> paths = new HashSet<>();
        private final LockKit.ReentrantLock lock = new LockKit.ReentrantLock();

        Errors(List<GraphQLError> errors) {
            this.errors = new ArrayList<>(errors);
        }

        void add(GraphQLError error, ResultPath fieldPath) {
            lock.runLocked(() -> {
                //
                // see https://spec.graphql.org/October2021/#sec-Handling-Field-Errors about how per
                // field errors should be handled - ie only once per field if it's already there for nullability
                // but unclear if it's not that error path
                //
                if (paths.add(fieldPath)) {
                    errors.add(error);
                }
            });
        }

        void add(GraphQLError error) {
            lock.runLocked(() -> {
                // see https://github.com/graphql-java/graphql-java/issues/888 on how the spec is unclear
                // on how exactly multiple errors should be handled - ie only once per field or not outside the nullability
                // aspect.
                if (error.getPath() != null) {
                    paths.add(ResultPath.fromList(error.getPath()));
                }
                errors.add(error);
            });
        }

        void addAll(List<GraphQLError> newErrors) {
            // we are locked because we set two fields at once
            lock.runLocked(() -> {
                Set<ResultPath> newPaths = new HashSet<>();
                for (GraphQLError error : newErrors) {
                    // see add()
                    if (error.getPath() != null) {
                        newPaths.add(ResultPath.fromList(error.getPath()));
                    }
                }
                paths.addAll(newPaths);
                errors.addAll(newErrors);
            });
        }

        List<GraphQLError> toList() {
            return lock.callLocked(() -> ImmutableList.copyOf(errors));
        }
    }
}

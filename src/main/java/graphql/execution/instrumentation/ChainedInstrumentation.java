package graphql.execution.instrumentation;

import com.google.common.collect.ImmutableList;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.Internal;
import graphql.PublicApi;
import graphql.execution.Async;
import graphql.execution.DataFetcherResult;
import graphql.execution.ExecutionContext;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.language.Document;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLSchema;
import graphql.validation.ValidationError;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

import static graphql.Assert.assertNotNull;

/**
 * This allows you to chain together a number of {@link graphql.execution.instrumentation.Instrumentation} implementations
 * and run them in sequence.  The list order of instrumentation objects is always guaranteed to be followed and
 * the {@link graphql.execution.instrumentation.InstrumentationState} objects they create will be passed back to the originating
 * implementation.
 *
 * @see graphql.execution.instrumentation.Instrumentation
 */
@PublicApi
@NullMarked
public class ChainedInstrumentation implements Instrumentation {

    // This class is inspired from https://github.com/leangen/graphql-spqr/blob/master/src/main/java/io/leangen/graphql/GraphQLRuntime.java#L80

    protected final ImmutableList<Instrumentation> instrumentations;
    private final int fieldCallbacksOfMembers;

    public ChainedInstrumentation(List<Instrumentation> instrumentations) {
        this.instrumentations = ImmutableList.copyOf(assertNotNull(instrumentations));
        int callbacks = 0;
        for (Instrumentation instrumentation : this.instrumentations) {
            callbacks |= FieldCallbacks.implementedBy(instrumentation);
        }
        this.fieldCallbacksOfMembers = isPlainChain(this) ? callbacks : FieldCallbacks.ALL;
    }

    public ChainedInstrumentation(Instrumentation... instrumentations) {
        this(Arrays.asList(instrumentations));
    }

    /**
     * @return the list of instrumentations in play
     */
    public List<Instrumentation> getInstrumentations() {
        return instrumentations;
    }

    /**
     * @return true if this is one of our own chains, which does nothing but call its members.  A derived class might override
     * anything, including the protected methods that go over the members.
     */
    @Internal
    static boolean isPlainChain(Instrumentation instrumentation) {
        Class<?> type = instrumentation.getClass();
        return type == ChainedInstrumentation.class || type == NoContextChainedInstrumentation.class;
    }

    @Internal
    int fieldCallbacksOfMembers() {
        return fieldCallbacksOfMembers;
    }

    /**
     * @return true if calling the members would do nothing.  A missing state is a mistake of the caller that is reported either way.
     */
    private boolean noMemberImplements(int fieldCallback, @Nullable InstrumentationState state) {
        if ((fieldCallbacksOfMembers & fieldCallback) != 0) {
            return false;
        }
        if (!instrumentations.isEmpty()) {
            asChainedState(state);
        }
        return true;
    }

    /**
     * Chained instrumentation always materializes a {@link ChainedInstrumentationState} via
     * {@link #createStateAsync(InstrumentationCreateStateParameters)}. Callback {@code state} is still
     * {@link Nullable} to match the optional-state contract of {@link Instrumentation}.
     */
    private static ChainedInstrumentationState asChainedState(@Nullable InstrumentationState state) {
        return (ChainedInstrumentationState) assertNotNull(state);
    }

    private <T> @Nullable InstrumentationContext<T> chainedCtx(@Nullable InstrumentationState state, BiFunction<Instrumentation, @Nullable InstrumentationState, @Nullable InstrumentationContext<T>> mapper) {
        // if we have zero or 1 instrumentations (and 1 is the most common), then we can avoid an object allocation
        // of the ChainedInstrumentationContext since it won't be needed
        if (instrumentations.isEmpty()) {
            return SimpleInstrumentationContext.noOp();
        }
        return chainedCtx(state, SimpleInstrumentationContext.<T>noOp(), mapper, ChainedInstrumentationContext::new);
    }

    /**
     * Calls every member and combines the contexts they return into one, which is only needed if more than one of them does something
     */
    private <C> @Nullable C chainedCtx(@Nullable InstrumentationState state, C noOp,
                                       BiFunction<Instrumentation, @Nullable InstrumentationState, @Nullable C> mapper,
                                       Function<ImmutableList<C>, C> combiner) {
        ChainedInstrumentationState chainedInstrumentationState = asChainedState(state);
        if (instrumentations.size() == 1) {
            return mapper.apply(instrumentations.get(0), chainedInstrumentationState.getState(0));
        }
        if (!isPlainChain(this)) {
            return combiner.apply(chainedMapAndDropNulls(chainedInstrumentationState, mapper));
        }
        return combineContexts(chainedInstrumentationState, noOp, mapper, combiner);
    }

    private <C> C combineContexts(ChainedInstrumentationState chainedInstrumentationState, C noOp,
                                  BiFunction<Instrumentation, @Nullable InstrumentationState, @Nullable C> mapper,
                                  Function<ImmutableList<C>, C> combiner) {
        @Nullable C firstContext = null;
        ImmutableList.Builder<C> builder = null;
        for (int i = 0; i < instrumentations.size(); i++) {
            @Nullable C context = mapper.apply(instrumentations.get(i), chainedInstrumentationState.getState(i));
            if (context == null || context == noOp) {
                continue;
            }
            if (firstContext == null) {
                firstContext = context;
                continue;
            }
            if (builder == null) {
                builder = ImmutableList.builder();
                builder.add(firstContext);
            }
            builder.add(context);
        }
        if (builder != null) {
            return combiner.apply(builder.build());
        }
        return firstContext != null ? firstContext : noOp;
    }

    private <T> T chainedInstrument(@Nullable InstrumentationState state, T input, ChainedInstrumentationFunction<Instrumentation, T, T> mapper) {
        ChainedInstrumentationState chainedInstrumentationState = asChainedState(state);
        for (int i = 0; i < instrumentations.size(); i++) {
            Instrumentation instrumentation = instrumentations.get(i);
            @Nullable InstrumentationState specificState = chainedInstrumentationState.getState(i);
            input = mapper.apply(instrumentation, specificState, input);
        }
        return input;
    }

    protected <T> ImmutableList<T> chainedMapAndDropNulls(@Nullable InstrumentationState state, BiFunction<Instrumentation, @Nullable InstrumentationState, @Nullable T> mapper) {
        ChainedInstrumentationState chainedInstrumentationState = asChainedState(state);
        ImmutableList.Builder<T> result = ImmutableList.builderWithExpectedSize(instrumentations.size());
        for (int i = 0; i < instrumentations.size(); i++) {
            Instrumentation instrumentation = instrumentations.get(i);
            @Nullable InstrumentationState specificState = chainedInstrumentationState.getState(i);
            @Nullable T value = mapper.apply(instrumentation, specificState);
            if (value != null) {
                result.add(value);
            }
        }
        return result.build();
    }

    protected void chainedConsume(@Nullable InstrumentationState state, BiConsumer<Instrumentation, @Nullable InstrumentationState> stateConsumer) {
        ChainedInstrumentationState chainedInstrumentationState = asChainedState(state);
        for (int i = 0; i < instrumentations.size(); i++) {
            Instrumentation instrumentation = instrumentations.get(i);
            @Nullable InstrumentationState specificState = chainedInstrumentationState.getState(i);
            stateConsumer.accept(instrumentation, specificState);
        }
    }

    @Override
    public CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
        return ChainedInstrumentationState.combineAll(instrumentations, parameters);
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginExecution(parameters, specificState));
    }


    @Override
    public @Nullable InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginParse(parameters, specificState));
    }


    @Override
    public @Nullable InstrumentationContext<List<ValidationError>> beginValidation(InstrumentationValidationParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginValidation(parameters, specificState));
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginExecuteOperation(parameters, specificState));
    }

    @Override
    public @Nullable InstrumentationContext<Void> beginReactiveResults(InstrumentationReactiveResultsParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginReactiveResults(parameters, specificState));
    }

    @Override
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        if (instrumentations.isEmpty() || noMemberImplements(FieldCallbacks.EXECUTION_STRATEGY, state)) {
            return ExecutionStrategyInstrumentationContext.NOOP;
        }
        return chainedCtx(state, ExecutionStrategyInstrumentationContext.NOOP,
                (instrumentation, specificState) -> instrumentation.beginExecutionStrategy(parameters, specificState),
                ChainedExecutionStrategyInstrumentationContext::new);
    }

    @Override
    public @Nullable ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        if (instrumentations.isEmpty() || noMemberImplements(FieldCallbacks.EXECUTE_OBJECT, state)) {
            return ExecuteObjectInstrumentationContext.NOOP;
        }
        return chainedCtx(state, ExecuteObjectInstrumentationContext.NOOP,
                (instrumentation, specificState) -> instrumentation.beginExecuteObject(parameters, specificState),
                ChainedExecuteObjectInstrumentationContext::new);
    }

    @ExperimentalApi
    @Override
    public @Nullable InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginDeferredField(parameters, specificState));
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginSubscribedFieldEvent(parameters, specificState));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        if (noMemberImplements(FieldCallbacks.FIELD_EXECUTION, state)) {
            return SimpleInstrumentationContext.noOp();
        }
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginFieldExecution(parameters, specificState));
    }

    @SuppressWarnings("deprecation")
    @Override
    public @Nullable InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        if (noMemberImplements(FieldCallbacks.FIELD_FETCH, state)) {
            return SimpleInstrumentationContext.noOp();
        }
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginFieldFetch(parameters, specificState));
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        if (instrumentations.isEmpty() || noMemberImplements(FieldCallbacks.FIELD_FETCHING, state)) {
            return FieldFetchingInstrumentationContext.NOOP;
        }
        ChainedInstrumentationState chainedInstrumentationState = asChainedState(state);
        if (instrumentations.size() == 1) {
            return instrumentations.get(0).beginFieldFetching(parameters, chainedInstrumentationState.getState(0));
        }
        // unlike the other callbacks this one has never gone through chainedMapAndDropNulls(), so derived classes don't expect it to
        return combineContexts(chainedInstrumentationState, FieldFetchingInstrumentationContext.NOOP,
                (instrumentation, specificState) -> instrumentation.beginFieldFetching(parameters, specificState),
                ChainedFieldFetchingInstrumentationContext::new);
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, @Nullable InstrumentationState state) {
        if (noMemberImplements(FieldCallbacks.FIELD_COMPLETION, state)) {
            return SimpleInstrumentationContext.noOp();
        }
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginFieldCompletion(parameters, specificState));
    }


    @Override
    public @Nullable InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters, @Nullable InstrumentationState state) {
        if (noMemberImplements(FieldCallbacks.FIELD_LIST_COMPLETION, state)) {
            return SimpleInstrumentationContext.noOp();
        }
        return chainedCtx(state, (instrumentation, specificState) -> instrumentation.beginFieldListCompletion(parameters, specificState));
    }

    @Override
    public ExecutionInput instrumentExecutionInput(ExecutionInput executionInput, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedInstrument(state, executionInput, (instrumentation, specificState, accumulator) -> instrumentation.instrumentExecutionInput(accumulator, parameters, specificState));
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedInstrument(state, documentAndVariables, (instrumentation, specificState, accumulator) ->
                instrumentation.instrumentDocumentAndVariables(accumulator, parameters, specificState));
    }

    @Override
    public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedInstrument(state, schema, (instrumentation, specificState, accumulator) ->
                instrumentation.instrumentSchema(accumulator, parameters, specificState));
    }

    @Override
    public ExecutionContext instrumentExecutionContext(ExecutionContext executionContext, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return chainedInstrument(state, executionContext, (instrumentation, specificState, accumulator) ->
                instrumentation.instrumentExecutionContext(accumulator, parameters, specificState));
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        // here even an empty chain needs a state
        asChainedState(state);
        if (noMemberImplements(FieldCallbacks.INSTRUMENT_DATA_FETCHER, state)) {
            return dataFetcher;
        }
        return chainedInstrument(state, dataFetcher, (Instrumentation instrumentation, @Nullable InstrumentationState specificState, DataFetcher<?> accumulator) ->
                instrumentation.instrumentDataFetcher(accumulator, parameters, specificState));
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        if (!isPlainChain(this)) {
            return instrumentExecutionResultViaMap(executionResult, parameters, state);
        }
        return instrumentExecutionResult(0, executionResult, parameters, asChainedState(state));
    }

    private CompletableFuture<ExecutionResult> instrumentExecutionResultViaMap(ExecutionResult executionResult, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        ImmutableList<Map.Entry<Instrumentation, @Nullable InstrumentationState>> entries = chainedMapAndDropNulls(state, AbstractMap.SimpleEntry::new);
        CompletableFuture<List<ExecutionResult>> resultsFuture = Async.eachSequentially(entries, (entry, prevResults) -> {
            Instrumentation instrumentation = entry.getKey();
            @Nullable InstrumentationState specificState = entry.getValue();
            ExecutionResult lastResult = !prevResults.isEmpty() ? prevResults.get(prevResults.size() - 1) : executionResult;
            return instrumentation.instrumentExecutionResult(lastResult, parameters, specificState);
        });
        return resultsFuture.thenApply((results) -> results.isEmpty() ? executionResult : results.get(results.size() - 1));
    }

    /**
     * Each member is given the result of the one before it, starting at the given member. As long as those results are there we don't need more futures.
     */
    @SuppressWarnings("NullAway") // a member should not return null, but we have always passed it on as a null result
    private CompletableFuture<ExecutionResult> instrumentExecutionResult(int from, ExecutionResult executionResult, InstrumentationExecutionParameters parameters, ChainedInstrumentationState state) {
        ExecutionResult lastResult = executionResult;
        for (int i = from; i < instrumentations.size(); i++) {
            CompletableFuture<ExecutionResult> resultCF;
            try {
                resultCF = instrumentations.get(i).instrumentExecutionResult(lastResult, parameters, state.getState(i));
            } catch (Exception e) {
                return CompletableFuture.failedFuture(new CompletionException(e));
            }
            if (!isNullOrPlainValue(resultCF)) {
                int next = i + 1;
                // a future of our own first, or else one of a derived class would decide about the class of ours
                CompletableFuture<ExecutionResult> pendingCF = resultCF;
                return CompletableFuture.completedFuture(executionResult).thenCompose(ignored -> pendingCF).thenCompose(result -> instrumentExecutionResult(next, result, parameters, state));
            }
            lastResult = resultCF == null ? null : resultCF.join();
        }
        return CompletableFuture.completedFuture(lastResult);
    }

    private static boolean isNullOrPlainValue(@Nullable CompletableFuture<?> future) {
        return future == null || Async.isPlainValue(future);
    }

    static class ChainedInstrumentationState implements InstrumentationState {
        private final List<@Nullable InstrumentationState> instrumentationStates;

        private ChainedInstrumentationState(List<@Nullable InstrumentationState> instrumentationStates) {
            this.instrumentationStates = instrumentationStates;
        }

        private @Nullable InstrumentationState getState(int index) {
            return instrumentationStates.get(index);
        }

        private static CompletableFuture<InstrumentationState> combineAll(List<Instrumentation> instrumentations, InstrumentationCreateStateParameters parameters) {
            @SuppressWarnings("unchecked")
            @Nullable CompletableFuture<InstrumentationState>[] stateCFs = new CompletableFuture[instrumentations.size()];
            boolean allPresent = true;
            for (int i = 0; i < stateCFs.length; i++) {
                // state can be null including the CF so handle that
                stateCFs[i] = instrumentations.get(i).createStateAsync(parameters);
                allPresent = allPresent && isNullOrPlainValue(stateCFs[i]);
            }
            if (allPresent) {
                return CompletableFuture.completedFuture(new ChainedInstrumentationState(statesOf(stateCFs)));
            }
            Async.CombinedBuilder<@Nullable InstrumentationState> builder = Async.ofExpectedSize(stateCFs.length);
            for (@Nullable CompletableFuture<InstrumentationState> stateCF : stateCFs) {
                builder.add(Async.<@Nullable InstrumentationState>orNullCompletedFuture(stateCF));
            }
            return builder.await().thenApply(ChainedInstrumentationState::new);
        }

        private static List<@Nullable InstrumentationState> statesOf(@Nullable CompletableFuture<InstrumentationState>[] stateCFs) {
            @Nullable InstrumentationState[] states = new InstrumentationState[stateCFs.length];
            for (int i = 0; i < states.length; i++) {
                CompletableFuture<InstrumentationState> stateCF = stateCFs[i];
                states[i] = stateCF == null ? null : stateCF.join();
            }
            return Arrays.asList(states);
        }
    }

    private static class ChainedInstrumentationContext<T> implements InstrumentationContext<T> {

        private final ImmutableList<InstrumentationContext<T>> contexts;

        ChainedInstrumentationContext(ImmutableList<InstrumentationContext<T>> contexts) {
            this.contexts = contexts;
        }

        @Override
        public void onDispatched() {
            contexts.forEach(InstrumentationContext::onDispatched);
        }

        @Override
        public void onCompleted(@Nullable T result, @Nullable Throwable t) {
            contexts.forEach(context -> context.onCompleted(result, t));
        }
    }

    private static class ChainedExecutionStrategyInstrumentationContext implements ExecutionStrategyInstrumentationContext {

        private final ImmutableList<ExecutionStrategyInstrumentationContext> contexts;

        ChainedExecutionStrategyInstrumentationContext(ImmutableList<ExecutionStrategyInstrumentationContext> contexts) {
            this.contexts = contexts;
        }

        @Override
        public void onDispatched() {
            contexts.forEach(InstrumentationContext::onDispatched);
        }

        @Override
        public void onCompleted(@Nullable ExecutionResult result, @Nullable Throwable t) {
            contexts.forEach(context -> context.onCompleted(result, t));
        }

        @Override
        public void onFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList) {
            contexts.forEach(context -> context.onFieldValuesInfo(fieldValueInfoList));
        }

        @Override
        public void onFieldValuesException() {
            contexts.forEach(ExecutionStrategyInstrumentationContext::onFieldValuesException);
        }
    }

    private static class ChainedExecuteObjectInstrumentationContext implements ExecuteObjectInstrumentationContext {

        private final ImmutableList<ExecuteObjectInstrumentationContext> contexts;

        ChainedExecuteObjectInstrumentationContext(ImmutableList<ExecuteObjectInstrumentationContext> contexts) {
            this.contexts = contexts;
        }

        @Override
        public void onDispatched() {
            contexts.forEach(InstrumentationContext::onDispatched);
        }

        @Override
        public void onCompleted(@Nullable Map<String, @Nullable Object> result, @Nullable Throwable t) {
            contexts.forEach(context -> context.onCompleted(result, t));
        }

        @Override
        public void onFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList) {
            contexts.forEach(context -> context.onFieldValuesInfo(fieldValueInfoList));
        }

        @Override
        public void onFieldValuesException() {
            contexts.forEach(ExecuteObjectInstrumentationContext::onFieldValuesException);
        }
    }

    private static class ChainedFieldFetchingInstrumentationContext implements FieldFetchingInstrumentationContext {

        private final ImmutableList<FieldFetchingInstrumentationContext> contexts;

        ChainedFieldFetchingInstrumentationContext(ImmutableList<FieldFetchingInstrumentationContext> contexts) {
            this.contexts = contexts;
        }

        @Override
        public void onDispatched() {
            contexts.forEach(FieldFetchingInstrumentationContext::onDispatched);
        }

        @Override
        public void onFetchedValue(@Nullable Object fetchedValue) {
            contexts.forEach(context -> context.onFetchedValue(fetchedValue));
        }

        @Override
        public void onExceptionHandled(DataFetcherResult<Object> dataFetcherResult) {
            contexts.forEach(context -> context.onExceptionHandled(dataFetcherResult));
        }

        @Override
        public void onCompleted(@Nullable Object result, @Nullable Throwable t) {
            contexts.forEach(context -> context.onCompleted(result, t));
        }
    }

    private static class ChainedDeferredExecutionStrategyInstrumentationContext implements InstrumentationContext<Object> {


        private final List<InstrumentationContext<Object>> contexts;

        ChainedDeferredExecutionStrategyInstrumentationContext(List<InstrumentationContext<Object>> contexts) {
            this.contexts = Collections.unmodifiableList(contexts);
        }

        @Override
        public void onDispatched() {
            contexts.forEach(InstrumentationContext::onDispatched);
        }

        @Override
        public void onCompleted(@Nullable Object result, @Nullable Throwable t) {
            contexts.forEach(context -> context.onCompleted(result, t));
        }
    }

    @FunctionalInterface
    private interface ChainedInstrumentationFunction<I, V, R> {
        R apply(I instrumentation, @Nullable InstrumentationState state, V value);
    }


}

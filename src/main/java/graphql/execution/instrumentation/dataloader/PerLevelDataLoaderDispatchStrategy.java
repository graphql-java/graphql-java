package graphql.execution.instrumentation.dataloader;

import graphql.Assert;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.Profiler;
import graphql.execution.DataLoaderDispatchStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.FieldValueInfo;
import graphql.execution.incremental.AlternativeCallContext;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import graphql.VisibleForTesting;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;

@Internal
@NullMarked
public class PerLevelDataLoaderDispatchStrategy implements DataLoaderDispatchStrategy {

    @VisibleForTesting
    final CallStack initialCallStack;
    private final ExecutionContext executionContext;
    private final boolean enableDataLoaderChaining;


    private final Profiler profiler;

    private final Map<AlternativeCallContext, CallStack> alternativeCallContextMap = new ConcurrentHashMap<>();

    /**
     * One mutable value for each level of the query, made when it is first asked for. Levels are small consecutive numbers, so this is an array
     * that grows. A value that has been handed out stays the value of its level, no matter how many threads make the array grow.
     */
    private static final class PerLevel<T> {
        private static final int INITIAL_LEVELS = 8;

        private final Supplier<T> newValue;
        private volatile AtomicReferenceArray<@Nullable T> values = new AtomicReferenceArray<>(INITIAL_LEVELS);

        PerLevel(Supplier<T> newValue) {
            this.newValue = newValue;
        }

        T get(int level) {
            AtomicReferenceArray<@Nullable T> values = this.values;
            T value = level < values.length() ? values.get(level) : null;
            return value != null ? value : makeValue(level);
        }

        private synchronized T makeValue(int level) {
            AtomicReferenceArray<@Nullable T> values = this.values;
            if (level >= values.length()) {
                values = grow(values, Math.max(level + 1, values.length() * 2));
                this.values = values;
            }
            T value = values.get(level);
            if (value == null) {
                value = newValue.get();
                values.set(level, value);
            }
            return value;
        }

        private static <T> AtomicReferenceArray<@Nullable T> grow(AtomicReferenceArray<@Nullable T> values, int length) {
            AtomicReferenceArray<@Nullable T> larger = new AtomicReferenceArray<>(length);
            for (int i = 0; i < values.length(); i++) {
                larger.set(i, values.get(i));
            }
            return larger;
        }

        synchronized void clear() {
            this.values = new AtomicReferenceArray<>(INITIAL_LEVELS);
        }
    }

    private static class ChainedDLStack {

        private final PerLevel<AtomicReference<@Nullable StateForLevel>> stateRefs = new PerLevel<>(AtomicReference::new);

        // a state for level points to a previous one
        // all the invocations that are linked together are the relevant invocations for the next dispatch
        private static class StateForLevel {
            final @Nullable DataLoader dataLoader;
            final boolean dispatchingStarted;
            final boolean dispatchingFinished;
            final boolean currentlyDelayedDispatching;
            final @Nullable StateForLevel prev;

            public StateForLevel(@Nullable DataLoader dataLoader,
                                 boolean dispatchingStarted,
                                 boolean dispatchingFinished,
                                 boolean currentlyDelayedDispatching,
                                 @Nullable StateForLevel prev) {
                this.dataLoader = dataLoader;
                this.dispatchingStarted = dispatchingStarted;
                this.dispatchingFinished = dispatchingFinished;
                this.currentlyDelayedDispatching = currentlyDelayedDispatching;
                this.prev = prev;
            }
        }


        public @Nullable StateForLevel aboutToStartDispatching(int level, boolean normalDispatchOrDelayed, boolean chained) {
            AtomicReference<@Nullable StateForLevel> currentStateRef = stateRefs.get(level);
            while (true) {
                StateForLevel currentState = currentStateRef.get();


                boolean dispatchingStarted = false;
                boolean dispatchingFinished = false;
                boolean currentlyDelayedDispatching = false;

                if (currentState != null) {
                    dispatchingStarted = currentState.dispatchingStarted;
                    dispatchingFinished = currentState.dispatchingFinished;
                    currentlyDelayedDispatching = currentState.currentlyDelayedDispatching;

                }

                if (!chained) {
                    if (normalDispatchOrDelayed) {
                        dispatchingStarted = true;
                    } else {
                        currentlyDelayedDispatching = true;
                    }
                }

                if (currentState == null || currentState.dataLoader == null) {
                    if (normalDispatchOrDelayed) {
                        dispatchingFinished = true;
                    } else {
                        currentlyDelayedDispatching = false;
                    }
                }

                StateForLevel newState = new StateForLevel(null, dispatchingStarted, dispatchingFinished, currentlyDelayedDispatching, null);

                if (currentStateRef.compareAndSet(currentState, newState)) {
                    return currentState;
                }
            }
        }


        public boolean newDataLoaderInvocation(int level, DataLoader dataLoader) {
            AtomicReference<@Nullable StateForLevel> currentStateRef = stateRefs.get(level);
            while (true) {
                StateForLevel currentState = currentStateRef.get();

                boolean dispatchingStarted = false;
                boolean dispatchingFinished = false;
                boolean currentlyDelayedDispatching = false;

                if (currentState != null) {
                    dispatchingStarted = currentState.dispatchingStarted;
                    dispatchingFinished = currentState.dispatchingFinished;
                    currentlyDelayedDispatching = currentState.currentlyDelayedDispatching;

                }

                // we need to start a new delayed dispatching if
                // the normal dispatching is finished and there is no currently delayed dispatching for this level
                boolean newDelayedInvocation = dispatchingFinished && !currentlyDelayedDispatching;
                if (newDelayedInvocation) {
                    currentlyDelayedDispatching = true;
                }

                StateForLevel newState = new StateForLevel(dataLoader, dispatchingStarted, dispatchingFinished, currentlyDelayedDispatching, currentState);

                if (currentStateRef.compareAndSet(currentState, newState)) {
                    return newDelayedInvocation;
                }
            }
        }

        public void clear() {
            stateRefs.clear();
        }

    }

    // package-private for testing
    static class CallStack {

        /**
         * We track three things per level:
         * - the number of execute object calls
         * - the number of object completion calls
         * - if the level is already dispatched
         * <p/>
         * The number of execute object calls is the number of times the execution
         * of a field with sub selection (meaning it is an object) started.
         * <p/>
         * For each execute object call there will be one matching object completion call,
         * indicating that the all fields in the sub selection have been fetched AND completed.
         * Completion implies the fetched value is "resolved" (CompletableFuture is completed if it was a CF)
         * and it the engine has processed it and called any needed subsequent execute object calls (if the result
         * was none null and of Object of [Object] (or [[Object]] etc).
         * <p/>
         * Together we know a that a level is ready for dispatch if:
         * - the parent was dispatched
         * - the #executeObject == #completionFinished in the grandparent level.
         * <p/>
         * The second condition implies that all execute object calls in the parent level happened
         * which again implies that all fetch fields in the current level have happened.
         * <p/>
         * For the first level we track only if all expected fetched field calls have happened.
         */

        /**
         * The whole algo is implemented lock free and relies purely on atomic updates of one long per level to handle concurrency, which has
         * <ul>
         * <li>the number of object completion calls in the lower 32 bits</li>
         * <li>the number of execute object calls in the 31 bits above</li>
         * <li>whether the level is dispatched in the top bit</li>
         * </ul>
         * Since one read gives all of them, a level is never judged on counts that belong to different moments.
         */
        private static final long ONE_COMPLETION_FINISHED = 1L;
        private static final long ONE_EXECUTE_OBJECT = 1L << 32;
        private static final long DISPATCHED = 1L << 63;

        private final PerLevel<AtomicLong> stateForLevel = new PerLevel<>(AtomicLong::new);

        private volatile int expectedFirstLevelFetchCount;
        private final AtomicInteger happenedFirstLevelFetchCount = new AtomicInteger();

        public final ChainedDLStack chainedDLStack = new ChainedDLStack();

        private final AtomicInteger deferredFragmentRootFieldsCompleted = new AtomicInteger();

        public CallStack() {
        }

        /**
         * @return the counts of a level as they are now. Contract tests look at this through reflection.
         */
        @VisibleForTesting
        StateForLevel get(int level) {
            return new StateForLevel(stateForLevel.get(level).get());
        }

        @VisibleForTesting
        static class StateForLevel {
            final int happenedCompletionFinishedCount;
            final int happenedExecuteObjectCalls;

            StateForLevel(long state) {
                this.happenedCompletionFinishedCount = completionFinishedCount(state);
                this.happenedExecuteObjectCalls = executeObjectCalls(state);
            }
        }

        private static int executeObjectCalls(long state) {
            return (int) ((state & ~DISPATCHED) >>> 32);
        }

        private static int completionFinishedCount(long state) {
            return (int) state;
        }

        void executeObjectHappened(int level) {
            stateForLevel.get(level).getAndAdd(ONE_EXECUTE_OBJECT);
        }

        void completionFinishedHappened(int level) {
            stateForLevel.get(level).getAndAdd(ONE_COMPLETION_FINISHED);
        }

        /**
         * Starts to count again with the one object the operation itself is
         */
        void startRootObject() {
            stateForLevel.get(0).set(ONE_EXECUTE_OBJECT);
        }

        /**
         * @return true if all execute object calls we know of have completed, and there was at least one
         */
        boolean allObjectsCompleted(int level) {
            long state = stateForLevel.get(level).get();
            int executeObjectCalls = executeObjectCalls(state);
            return executeObjectCalls > 0 && executeObjectCalls == completionFinishedCount(state);
        }

        boolean isDispatched(int level) {
            return stateForLevel.get(level).get() < 0;
        }

        /**
         * @return true if the level was not marked as dispatched before, so only one thread gets to dispatch it
         */
        boolean markAsDispatched(int level) {
            AtomicLong state = stateForLevel.get(level);
            while (true) {
                long current = state.get();
                if (current < 0) {
                    return false;
                }
                if (state.compareAndSet(current, current | DISPATCHED)) {
                    return true;
                }
            }
        }

        public void clear() {
            stateForLevel.clear();
            expectedFirstLevelFetchCount = 0;
            happenedFirstLevelFetchCount.set(0);
            deferredFragmentRootFieldsCompleted.set(0);
            chainedDLStack.clear();
        }
    }

    public PerLevelDataLoaderDispatchStrategy(ExecutionContext executionContext) {
        this.initialCallStack = new CallStack();
        this.executionContext = executionContext;

        GraphQLContext graphQLContext = executionContext.getGraphQLContext();

        this.enableDataLoaderChaining = graphQLContext.getBoolean(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING, false);
        this.profiler = executionContext.getProfiler();
    }


    @Override
    public void executionStrategy(ExecutionContext executionContext, ExecutionStrategyParameters parameters, int fieldCount) {
        Assert.assertTrue(parameters.getExecutionStepInfo().getPath().isRootPath());
        // no concurrency access happening
        initialCallStack.startRootObject();
        initialCallStack.expectedFirstLevelFetchCount = fieldCount;
    }

    @Override
    public void executionSerialStrategy(ExecutionContext executionContext, ExecutionStrategyParameters parameters) {
        CallStack callStack = getCallStack(parameters);
        callStack.clear();
        initialCallStack.startRootObject();
        // field count is always 1 for serial execution
        initialCallStack.expectedFirstLevelFetchCount = 1;
    }

    @Override
    public void executionStrategyOnFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList, ExecutionStrategyParameters parameters) {
        CallStack callStack = getCallStack(parameters);
        onCompletionFinished(0, callStack);

    }

    @Override
    public void executionStrategyOnFieldValuesException(Throwable t, ExecutionStrategyParameters parameters) {
        CallStack callStack = getCallStack(parameters);
        onCompletionFinished(0, callStack);
    }


    @Override
    public void executeObject(ExecutionContext executionContext, ExecutionStrategyParameters parameters, int fieldCount) {
        executeObject(parameters.getPath().getLevel(), parameters.getAlternativeCallContext());
    }

    @Override
    public void executeObject(int level, @Nullable AlternativeCallContext alternativeCallContext) {
        getCallStack(alternativeCallContext).executeObjectHappened(level);
    }

    @Override
    public void executeObjectOnFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList, ExecutionStrategyParameters parameters) {
        executeObjectOnFieldValuesDone(parameters.getPath().getLevel(), parameters.getAlternativeCallContext());
    }

    @Override
    public void executeObjectOnFieldValuesException(Throwable t, ExecutionStrategyParameters parameters) {
        executeObjectOnFieldValuesDone(parameters.getPath().getLevel(), parameters.getAlternativeCallContext());
    }

    @Override
    public void executeObjectOnFieldValuesDone(int level, @Nullable AlternativeCallContext alternativeCallContext) {
        onCompletionFinished(level, getCallStack(alternativeCallContext));
    }


    private void onCompletionFinished(int level, CallStack callStack) {
        callStack.completionFinishedHappened(level);

        // due to synchronous DataFetcher the completion calls on higher levels
        // can happen before the completion calls on lower level
        // this means sometimes a lower level completion means multiple levels are ready
        // hence this loop here until a level is not ready or already dispatched
        int currentLevel = level + 2;
        while (true) {
            boolean levelReady;
            if (callStack.isDispatched(currentLevel)) {
                break;
            }
            levelReady = markLevelAsDispatchedIfReady(currentLevel, callStack);
            if (levelReady) {
                dispatch(currentLevel, callStack);
            } else {
                break;
            }
            currentLevel++;
        }

    }


    @Override
    public void fieldFetched(ExecutionContext executionContext,
                             ExecutionStrategyParameters executionStrategyParameters,
                             DataFetcher<?> dataFetcher,
                             Object fetchedValue,
                             Supplier<DataFetchingEnvironment> dataFetchingEnvironment) {
        fieldFetched(executionStrategyParameters.getPath().getLevel(), executionStrategyParameters.getAlternativeCallContext());
    }

    @Override
    public void fieldFetched(int level, @Nullable AlternativeCallContext alternativeCallContext) {
        CallStack callStack = getCallStack(alternativeCallContext);
        if (level == 1 || (alternativeCallContext != null && level == alternativeCallContext.getStartLevel())) {
            int happenedFirstLevelFetchCount = callStack.happenedFirstLevelFetchCount.incrementAndGet();
            if (happenedFirstLevelFetchCount == callStack.expectedFirstLevelFetchCount) {
                callStack.markAsDispatched(level);
                dispatch(level, callStack);
            }
        }
    }


    @Override
    public void newSubscriptionExecution(AlternativeCallContext alternativeCallContext) {
        CallStack callStack = new CallStack();
        alternativeCallContextMap.put(alternativeCallContext, callStack);

    }

    @Override
    public void subscriptionEventCompletionDone(AlternativeCallContext alternativeCallContext) {
        CallStack callStack = getCallStack(alternativeCallContext);
        // this means the single root field is completed (it was never "fetched" because it is
        // the event payload) and we can mark level 1 (root fields) as dispatched and level 0 as completed
        callStack.markAsDispatched(1);
        callStack.executeObjectHappened(0);
        onCompletionFinished(0, callStack);
    }

    @Override
    public void subscriptionEventExecutionDone(AlternativeCallContext alternativeCallContext) {
        alternativeCallContextMap.remove(alternativeCallContext);
    }

    @Override
    public void deferredOnFieldValue(String resultKey, FieldValueInfo fieldValueInfo, Throwable throwable, ExecutionStrategyParameters parameters) {
        CallStack callStack = getCallStack(parameters);
        int deferredFragmentRootFieldsCompleted = callStack.deferredFragmentRootFieldsCompleted.incrementAndGet();
        Assert.assertNotNull(parameters.getAlternativeCallContext());
        if (deferredFragmentRootFieldsCompleted == parameters.getAlternativeCallContext().getFields()) {
            onCompletionFinished(parameters.getAlternativeCallContext().getStartLevel() - 1, callStack);
        }

    }


    private CallStack getCallStack(ExecutionStrategyParameters parameters) {
        return getCallStack(parameters.getAlternativeCallContext());
    }

    private CallStack getCallStack(@Nullable AlternativeCallContext alternativeCallContext) {
        if (alternativeCallContext == null) {
            return this.initialCallStack;
        } else {
            return alternativeCallContextMap.computeIfAbsent(alternativeCallContext, k -> {
                /*
                  This is only for handling deferred cases. Subscription cases will also get a new callStack, but
                  it is explicitly created in `newSubscriptionExecution`.
                  The reason we are doing this lazily is, because we don't have explicit startDeferred callback.
                 */
                CallStack callStack = new CallStack();
                // on which level the fields are
                int startLevel = k.getStartLevel();
                // how many fields are deferred on this level
                int fields = k.getFields();
                if (startLevel > 1) {
                    // parent level is considered dispatched and all fields completed (meaning the grandparent level has all object completion call happened)
                    callStack.markAsDispatched(startLevel - 1);
                    callStack.executeObjectHappened(startLevel - 2);
                    callStack.completionFinishedHappened(startLevel - 2);
                }
                // the parent will have one completion therefore we set the expectation to 1
                callStack.executeObjectHappened(startLevel - 1);

                // for the current level we set the fetch expectations
                callStack.expectedFirstLevelFetchCount = fields;
                return callStack;
            });
        }
    }


    @VisibleForTesting
    boolean markLevelAsDispatchedIfReady(int level, CallStack callStack) {
        // if another thread came before us, then they will take care of dispatching
        return isLevelReady(level, callStack) && callStack.markAsDispatched(level);
    }


    private boolean isLevelReady(int level, CallStack callStack) {
        Assert.assertTrue(level > 1);
        // we expect that parent has been dispatched and that all parents fields are completed
        // all parent fields completed means all parent parent on completions finished calls must have happened
        return callStack.isDispatched(level - 1) && callStack.allObjectsCompleted(level - 2);
    }

    void dispatch(int level, CallStack callStack) {
        if (!enableDataLoaderChaining) {
            profiler.oldStrategyDispatchingAll(level);
            DataLoaderRegistry dataLoaderRegistry = executionContext.getDataLoaderRegistry();
            dispatchAll(dataLoaderRegistry, level);
            return;
        }
        dispatchDLCFImpl(level, callStack, true, false);
    }

    private void dispatchAll(DataLoaderRegistry dataLoaderRegistry, int level) {
        dataLoaderRegistry.dispatchAll();
    }

    private void dispatchDLCFImpl(int level, CallStack callStack, boolean normalOrDelayed, boolean chained) {

        ChainedDLStack.StateForLevel stateForLevel = callStack.chainedDLStack.aboutToStartDispatching(level, normalOrDelayed, chained);
        if (stateForLevel == null || stateForLevel.dataLoader == null) {
            return;
        }

        List<CompletableFuture> allDispatchedCFs = new ArrayList<>();
        while (stateForLevel != null && stateForLevel.dataLoader != null) {
            CompletableFuture<List> dispatch = stateForLevel.dataLoader.dispatch();
            allDispatchedCFs.add(dispatch);
            stateForLevel = stateForLevel.prev;
        }
        CompletableFuture.allOf(allDispatchedCFs.toArray(new CompletableFuture[0]))
                .whenComplete((unused, throwable) -> {
                    dispatchDLCFImpl(level, callStack, normalOrDelayed, true);
                        }
                );

    }


    public void newDataLoaderInvocation(int level,
                                        DataLoader dataLoader,
                                        @Nullable AlternativeCallContext alternativeCallContext) {
        if (!enableDataLoaderChaining) {
            return;
        }
        CallStack callStack = getCallStack(alternativeCallContext);
        boolean newDelayedInvocation = callStack.chainedDLStack.newDataLoaderInvocation(level, dataLoader);
        if (newDelayedInvocation) {
            dispatchDLCFImpl(level, callStack, false, false);
        }
    }


}

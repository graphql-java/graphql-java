import com.google.common.collect.ImmutableList;
import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.ProfilerResult;
import graphql.execution.AbortExecutionException;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.EngineRunningObserver;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionId;
import graphql.execution.ExecutionIdProvider;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.DataFetcherResult;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.NoContextChainedInstrumentation;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.dataloader.DataLoaderDispatchingContextKeys;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import graphql.extensions.ExtensionsBuilder;
import graphql.extensions.ExtensionsMerger;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.Document;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.validation.ValidationError;
import org.dataloader.BatchLoader;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderOptions;
import org.dataloader.DataLoaderRegistry;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * Runs requests through {@link GraphQL} with everything around the engine configured at random, and renders the order in which user code
 * was called along with the result. Asynchronous values are completed by the driving thread in a seeded order, so a run is deterministic.
 */
public class RequestCases {
    static final String SDL = """
            type Query { hello(a: Int = 3, b: String): String item(id: ID): Item items: [Item!] boom: String nn: String! ext: String dump(x: [Int]): String loaded(k: ID): Item
              viaMany(k: [ID]): [Item] result: Item node: Node cancel: String slow: String }
            type Mutation { add(n: Int): Item addLoaded(k: ID): Item }
            type Subscription { events: Item }
            interface Node { id: ID }
            type Item implements Node { id: ID name: String parent: Item friends: [Item] sync: Item syncs: [Item] bad: String need: String! chained: Item }
            """;
    static final String[] OPERATIONS = {
            "{ hello }",
            "{ hello(a: 5, b: \"x\") h2: hello }",
            "query Q($k: ID!, $s: Boolean = true) { loaded(k: $k) { id name @include(if: $s) } hello @skip(if: $s) }",
            "{ item { id name parent { id friends { id name } } sync { id } } }",
            "{ items { id name parent { id name parent { id } } friends { name parent { name } } } }",
            "{ items { sync { parent { id } syncs { parent { id } } } parent { id } } a: loaded(k: 4) { friends { id } parent { parent { id } } } }",
            "{ a: loaded(k: 1) { friends { friends { id } } } b: loaded(k: 1) { id } c: loaded(k: 2) { parent { friends { id } } } }",
            "{ viaMany(k: [1, 2, 3]) { name chained { id chained { id } } } loaded(k: 7) { chained { chained { name } } } }",
            "{ boom hello item { bad need name } }",
            "{ nn hello }",
            "{ ext hello items { id } }",
            "{ dump(x: [1, 2]) d2: dump }",
            "{ result { id name } }",
            "{ node { __typename id ... on Item { name parent { id } } } }",
            "{ cancel slow items { parent { id } } }",
            "{ slow s2: slow hello }",
            "mutation { a: add(n: 1) { id parent { id } } b: addLoaded(k: 2) { id parent { id } } c: add { friends { id } } }",
            "subscription { events { id parent { id name } friends { parent { id } } } }",
            "{ hello ... @defer { slow item { parent { id } } } items { id ... @defer(label: \"x\") { parent { id name } friends { id } } } }",
            "{ __schema { queryType { name } } hello }",
            "query A { hello } query B { slow }",
            "{ hello",
            "{ unknown }",
            "",
    };

    private static final GraphQLSchema SCHEMA = schema();
    private static final ThreadLocal<Case> CURRENT = new ThreadLocal<>();

    static String run(long seed) {
        Case current = new Case(new Random(seed));
        CURRENT.set(current);
        try {
            return current.run();
        } finally {
            CURRENT.remove();
        }
    }

    /** The state of one request; user code finds it through the thread, since everything happens on the driving thread */
    static class Case {
        final Random random;
        final StringBuilder log = new StringBuilder();
        final List<Runnable> pending = new ArrayList<>();
        final Map<String, CompletableFuture<?>> known = new HashMap<>();
        final Set<Object> returned = Collections.newSetFromMap(new IdentityHashMap<>());
        final boolean lateBatches;
        final int asyncEvery;
        ExecutionInput input;
        // GraphQL.execute blocks this thread, so nothing may be left for it to complete
        boolean blocking;

        Case(Random random) {
            this.random = random;
            this.lateBatches = random.nextBoolean();
            this.asyncEvery = 1 + random.nextInt(4);
        }

        void log(String line) {
            log.append(line).append('\n');
        }

        <T> CompletableFuture<T> later(T value) {
            if (blocking) {
                return CompletableFuture.completedFuture(value);
            }
            CompletableFuture<T> future = random.nextInt(8) == 0 ? new OwnFuture<>() : new CompletableFuture<>();
            returned.add(future);
            pending.add(() -> future.complete(value));
            return future;
        }

        /** What user code returns as a future that is ready: sometimes of a derived class, sometimes one it has returned before. */
        @SuppressWarnings("unchecked")
        <T> CompletableFuture<T> ready(T value) {
            int roll = random.nextInt(8);
            CompletableFuture<T> future = roll == 0 ? new OwnFuture<>() : roll == 1 ? (CompletableFuture<T>) known.computeIfAbsent(String.valueOf(value), key -> new CompletableFuture<>()) : new CompletableFuture<>();
            future.complete(value);
            returned.add(future);
            return future;
        }

        void drain() {
            while (!pending.isEmpty()) {
                Runnable next = pending.remove(random.nextInt(pending.size()));
                log("-- complete");
                next.run();
            }
        }

        String run() {
            GraphQL.Builder builder = GraphQL.newGraphQL(SCHEMA);
            Instrumentation instrumentation = instrumentation();
            if (instrumentation instanceof ChainedInstrumentation && random.nextInt(10) == 0) {
                callWithoutState(instrumentation);
            }
            if (instrumentation != null) {
                builder.instrumentation(instrumentation);
            }
            switch (random.nextInt(8)) {
                case 0, 1, 2 -> builder.executionIdProvider(idProvider(false));
                case 3 -> builder.executionIdProvider(idProvider(random.nextInt(4) == 0));
                default -> { }
            }
            PreparsedDocumentProvider preparsed = preparsedProvider();
            if (preparsed != null) {
                builder.preparsedDocumentProvider(preparsed);
            }
            if (random.nextInt(6) == 0) {
                builder.queryExecutionStrategy(random.nextBoolean() ? new AsyncExecutionStrategy() { } : new AsyncExecutionStrategy() {
                    @Override
                    public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
                        CompletableFuture<ExecutionResult> result = super.execute(context, parameters);
                        return result.isDone() && !result.isCompletedExceptionally() ? ready(result.join()) : result;
                    }
                });
            }
            if (random.nextInt(10) == 0) {
                builder.doNotAutomaticallyDispatchDataLoader();
            }
            GraphQL graphQL = builder.build();
            String operation = OPERATIONS[random.nextInt(OPERATIONS.length)];
            int runs = preparsed != null && random.nextBoolean() ? 2 : 1;
            for (int i = 0; i < runs; i++) {
                log("== " + operation);
                request(graphQL, operation);
            }
            return "request\n" + log.toString().replaceAll("0x[0-9a-f]+|@[0-9a-f]{5,8}\\b", "");
        }

        private void request(GraphQL graphQL, String operation) {
            blocking = random.nextInt(3) == 0;
            input = input(operation);
            if (random.nextInt(25) == 0) {
                input.cancel();
            }
            CompletableFuture<ExecutionResult> future = null;
            try {
                if (blocking) {
                    result("execute", graphQL.execute(input));
                } else {
                    future = graphQL.executeAsync(input);
                    log("returned done=" + future.isDone() + " " + future.getClass().getSimpleName() + " of user code=" + returned.contains(future));
                    if (random.nextInt(25) == 0) {
                        input.cancel();
                    }
                    if (random.nextInt(4) == 0) {
                        future.whenComplete((result, throwable) -> log("user callback " + (result != null) + " " + chain(throwable)));
                    }
                }
            } catch (Throwable e) {
                log("threw " + chain(e));
            }
            drain();
            if (future != null) {
                if (!future.isDone()) {
                    log("hanging");
                } else {
                    try {
                        result("async", future.join());
                    } catch (Throwable e) {
                        log("failed " + chain(e));
                    }
                }
                drain();
            }
            context(input);
        }

        private void context(ExecutionInput input) {
            ProfilerResult profile = input.getGraphQLContext().get(ProfilerResult.PROFILER_CONTEXT_KEY);
            if (profile != null) {
                try {
                    Map<String, Object> summary = new TreeMap<>(profile.shortSummaryMap());
                    summary.keySet().removeIf(key -> key.toLowerCase(Locale.ROOT).contains("time") || key.equals("executionId"));
                    log("profile " + summary + " " + new TreeMap<>(profile.getDataFetcherResultType()));
                } catch (AssertException e) {
                    log("profile of a request that never got to its operation");
                }
            }
            log("context keys " + input.getGraphQLContext().stream().map(entry -> String.valueOf(entry.getKey())).sorted().toList());
        }

        private void result(String how, ExecutionResult result) {
            if (result == null) {
                log(how + " null result");
                return;
            }
            log(how + " " + result.getClass().getSimpleName() + " present=" + result.isDataPresent() + " ext=" + result.getExtensions());
            Object data = result.getData();
            if (data instanceof Publisher) {
                subscribe((Publisher<?>) data, "event");
            } else {
                log(String.valueOf(result.toSpecification()));
            }
            if (result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null) {
                subscribe(incremental.getIncrementalItemPublisher(), "incremental");
            }
        }

        private void subscribe(Publisher<?> publisher, String name) {
            publisher.subscribe(new Subscriber<Object>() {
                @Override
                public void onSubscribe(Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(Object item) {
                    if (item instanceof ExecutionResult) {
                        log(name + " " + ((ExecutionResult) item).toSpecification());
                    } else {
                        log(name + " " + ((graphql.incremental.DelayedIncrementalPartialResult) item).toSpecification());
                    }
                }

                @Override
                public void onError(Throwable throwable) {
                    log(name + " error " + chain(throwable));
                }

                @Override
                public void onComplete() {
                    log(name + " complete");
                }
            });
        }

        private ExecutionInput input(String operation) {
            ExecutionInput.Builder builder = ExecutionInput.newExecutionInput().query(operation).root("root").locale(Locale.ROOT);
            if (operation.contains("$k") ? random.nextInt(6) != 0 : random.nextInt(5) == 0) {
                builder.variables(Map.of("k", 3, "s", random.nextBoolean()));
            }
            if (random.nextInt(4) == 0) {
                builder.executionId(ExecutionId.from("given"));
            }
            if (operation.startsWith("query A") ? random.nextInt(4) != 0 : random.nextInt(12) == 0) {
                builder.operationName(random.nextInt(5) == 0 ? "Nope" : operation.startsWith("query A") ? "B" : "Q");
            }
            if (random.nextInt(4) == 0) {
                builder.localContext("local");
            }
            if (random.nextInt(4) == 0) {
                builder.context("legacy context");
            }
            if (random.nextInt(4) == 0) {
                builder.extensions(Map.of("in", 1));
            }
            Map<Object, Object> context = new LinkedHashMap<>();
            if (random.nextInt(5) == 0) {
                context.put(EngineRunningObserver.ENGINE_RUNNING_OBSERVER_KEY, (EngineRunningObserver) (id, graphQLContext, state) -> log("running " + show(id) + " " + state));
            }
            if (random.nextInt(8) == 0) {
                ExtensionsBuilder extensions = ExtensionsBuilder.newExtensionsBuilder(random.nextBoolean() ? ExtensionsMerger.DEFAULT : (left, right) -> {
                    Map<Object, Object> merged = new LinkedHashMap<>(right);
                    merged.putAll(left);
                    merged.put("merged", true);
                    return merged;
                });
                extensions.addValue("preset", 1);
                context.put(ExtensionsBuilder.class, extensions);
            } else if (random.nextInt(20) == 0) {
                context.put(ExtensionsBuilder.class, "not a builder");
            }
            if (operation.contains("@defer")) {
                context.put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, random.nextInt(5) != 0);
            }
            switch (random.nextInt(6)) {
                case 0, 1 -> context.put(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING, true);
                case 2 -> context.put(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_EXHAUSTED_DISPATCHING, true);
                default -> { }
            }
            builder.graphQLContext(context);
            // the profiler does not know the cancelled state, so a cancelled request makes it fail an assertion in both builds
            builder.profileExecution(random.nextInt(8) == 0 && !operation.contains("@defer"));
            if (!blocking && random.nextInt(10) != 0) {
                builder.dataLoaderRegistry(registry());
            }
            return builder.build();
        }

        private DataLoaderRegistry registry() {
            DataLoaderOptions options = DataLoaderOptions.newOptions().setMaxBatchSize(random.nextInt(4) == 0 ? 2 : -1).build();
            DataLoaderRegistry.Builder builder = DataLoaderRegistry.newRegistry();
            for (String name : List.of("items", "parents", "friends")) {
                BatchLoader<Object, Object> batch = keys -> {
                    log("batch " + name + " " + keys);
                    List<Object> values = new ArrayList<>();
                    for (Object key : keys) {
                        values.add(name.equals("friends") ? friends(key) : item(key));
                    }
                    if (keys.contains("9")) {
                        return CompletableFuture.failedFuture(new IllegalStateException("batch with 9"));
                    }
                    return lateBatches ? later(values) : CompletableFuture.completedFuture(values);
                };
                builder.register(name, DataLoaderFactory.newDataLoader(batch, options));
            }
            return builder.build();
        }

        private ExecutionIdProvider idProvider(boolean fails) {
            return (query, operationName, context) -> {
                log("provide id " + query.length() + " " + operationName + " " + context.getClass().getSimpleName());
                if (fails) {
                    throw new IllegalStateException("no id");
                }
                return ExecutionId.from("provided");
            };
        }

        private PreparsedDocumentProvider preparsedProvider() {
            Map<String, PreparsedDocumentEntry> cache = new HashMap<>();
            int kind = random.nextInt(14);
            return switch (kind) {
                case 0, 1, 2 -> (executionInput, compute) -> {
                    log("preparsed cached " + cache.containsKey(executionInput.getQuery()));
                    return ready(cache.computeIfAbsent(executionInput.getQuery(), key -> compute.apply(executionInput)));
                };
                case 3 -> (executionInput, compute) -> {
                    PreparsedDocumentEntry entry = compute.apply(executionInput.transform(b -> b.query("{ hello(a: 9) }")));
                    log("preparsed other query, errors=" + entry.hasErrors());
                    return ready(entry);
                };
                case 4 -> (executionInput, compute) -> later(executionInput).thenApply(compute);
                case 5 -> (executionInput, compute) -> ready(new PreparsedDocumentEntry(error("not allowed")));
                case 6 -> switch (random.nextInt(5)) {
                    case 0 -> (executionInput, compute) -> CompletableFuture.failedFuture(new IllegalStateException("preparsed failed"));
                    case 1 -> (executionInput, compute) -> {
                        throw new IllegalStateException("preparsed threw");
                    };
                    case 2 -> (executionInput, compute) -> {
                        throw new AbortExecutionException("preparsed aborted");
                    };
                    case 3 -> (executionInput, compute) -> CompletableFuture.completedFuture(null);
                    default -> (executionInput, compute) -> CompletableFuture.failedFuture(new AbortExecutionException("preparsed failed by abort"));
                };
                default -> null;
            };
        }

        private Instrumentation instrumentation() {
            int count = random.nextInt(5);
            List<Instrumentation> members = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                members.add(member("i" + i));
            }
            if (count == 0) {
                return random.nextInt(3) == 0 ? new ChainedInstrumentation() : null;
            }
            if (count == 1 && random.nextBoolean()) {
                return members.get(0);
            }
            if (random.nextInt(12) == 0) {
                return new NoContextChainedInstrumentation(members);
            }
            if (count > 2 && random.nextInt(3) == 0) {
                return new ChainedInstrumentation(new ChainedInstrumentation(members.subList(0, 2)), new ChainedInstrumentation(members.subList(2, count)));
            }
            return switch (random.nextInt(16)) {
                case 0 -> new ChainedInstrumentation(members) { };
                case 1, 2 -> new WatchedChain(members);
                default -> new ChainedInstrumentation(members);
            };
        }

        /** What a wrapper around a chain sees if it forgets to pass on the state */
        private void callWithoutState(Instrumentation chain) {
            without(chain, "beginExecution", () -> chain.beginExecution(null, null));
            without(chain, "beginParse", () -> chain.beginParse(null, null));
            without(chain, "beginValidation", () -> chain.beginValidation(null, null));
            without(chain, "beginExecuteOperation", () -> chain.beginExecuteOperation(null, null));
            without(chain, "beginReactiveResults", () -> chain.beginReactiveResults(null, null));
            without(chain, "beginExecutionStrategy", () -> chain.beginExecutionStrategy(null, null));
            without(chain, "beginExecuteObject", () -> chain.beginExecuteObject(null, null));
            without(chain, "beginDeferredField", () -> chain.beginDeferredField(null, null));
            without(chain, "beginSubscribedFieldEvent", () -> chain.beginSubscribedFieldEvent(null, null));
            without(chain, "beginFieldExecution", () -> chain.beginFieldExecution(null, null));
            without(chain, "beginFieldFetch", () -> chain.beginFieldFetch(null, null));
            without(chain, "beginFieldFetching", () -> chain.beginFieldFetching(null, null));
            without(chain, "beginFieldCompletion", () -> chain.beginFieldCompletion(null, null));
            without(chain, "beginFieldListCompletion", () -> chain.beginFieldListCompletion(null, null));
            without(chain, "instrumentExecutionInput", () -> chain.instrumentExecutionInput(null, null, null));
            without(chain, "instrumentDocumentAndVariables", () -> chain.instrumentDocumentAndVariables(null, null, null));
            without(chain, "instrumentSchema", () -> chain.instrumentSchema(null, null, null));
            without(chain, "instrumentExecutionContext", () -> chain.instrumentExecutionContext(null, null, null));
            without(chain, "instrumentDataFetcher", () -> chain.instrumentDataFetcher(null, null, null));
            without(chain, "instrumentExecutionResult", () -> chain.instrumentExecutionResult(null, null, null).join());
        }

        private void without(Instrumentation chain, String callback, Supplier<Object> call) {
            try {
                log("without state " + callback + " " + kind(call.get()));
            } catch (Throwable e) {
                log("without state " + callback + " " + chain(e));
            }
        }

        private Instrumentation member(String name) {
            return switch (random.nextInt(6)) {
                case 0 -> SimplePerformantInstrumentation.INSTANCE;
                case 1 -> new Instrumentation() { };
                case 2 -> new StateOnly(name);
                default -> new Logging(name, random);
            };
        }
    }

    /** Hands its class on to the futures that depend on it, as those of some frameworks do. */
    static class OwnFuture<T> extends CompletableFuture<T> {
        @Override
        public <U> CompletableFuture<U> newIncompleteFuture() {
            return new OwnFuture<>();
        }
    }

    static Case current() {
        return CURRENT.get();
    }

    static String show(ExecutionId id) {
        return id == null ? "no id" : id.toString().length() == 36 ? "generated" : id.toString();
    }

    static String chain(Throwable throwable) {
        StringBuilder out = new StringBuilder();
        for (Throwable t = throwable; t != null; t = t.getCause()) {
            out.append(t.getClass().getName()).append(": ").append(String.valueOf(t.getMessage()).replaceAll("@[0-9a-f]+", "@")).append(" <- ");
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    static GraphQLError error(String message) {
        return GraphqlErrorBuilder.newError().message(message).build();
    }

    static String kind(Object context) {
        return context == null ? "null"
                : context == FieldFetchingInstrumentationContext.NOOP || context == SimpleInstrumentationContext.<Object>noOp() ? "no-op" : context.getClass().getName();
    }

    /** Sees when the protected methods of a chain are called and what the per-field fetching callback makes of its members */
    static class WatchedChain extends ChainedInstrumentation {
        WatchedChain(List<Instrumentation> members) {
            super(members);
        }

        @Override
        protected <T> ImmutableList<T> chainedMapAndDropNulls(InstrumentationState state, BiFunction<Instrumentation, InstrumentationState, T> mapper) {
            ImmutableList<T> mapped = super.chainedMapAndDropNulls(state, mapper);
            current().log("mapped to " + mapped.size());
            return mapped;
        }

        @Override
        protected void chainedConsume(InstrumentationState state, BiConsumer<Instrumentation, InstrumentationState> consumer) {
            current().log("consume");
            super.chainedConsume(state, consumer);
        }

        @Override
        public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            FieldFetchingInstrumentationContext context = super.beginFieldFetching(parameters, state);
            current().log("fetching context " + kind(context));
            return context;
        }
    }

    record Name(String name) implements InstrumentationState { }

    /** Only needs state, like many real instrumentations */
    static class StateOnly extends SimplePerformantInstrumentation {
        final String name;

        StateOnly(String name) {
            this.name = name;
        }

        @Override
        public InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
            return new Name(name);
        }

        @Override
        public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            current().log("state only " + state);
            return super.instrumentExecutionResult(executionResult, parameters, state);
        }
    }

    /** Logs a random selection of the callbacks, returns every kind of context, and now and then aborts or fails */
    static class Logging implements Instrumentation {
        final String name;
        final long observed;
        final int abortAt;
        final int failAt;
        final int stateKind;
        final int resultKind;
        final int changeKind;
        final int contextKind;

        Logging(String name, Random random) {
            this.name = name;
            this.observed = random.nextInt(4) == 0 ? -1L : random.nextLong() & random.nextLong();
            this.abortAt = random.nextInt(6) == 0 ? random.nextInt(24) : -1;
            this.failAt = random.nextInt(25) == 0 ? random.nextInt(24) : -1;
            this.stateKind = random.nextInt(12);
            this.resultKind = random.nextInt(10);
            this.changeKind = random.nextInt(24);
            this.contextKind = random.nextInt(40);
        }

        /** @return true if this callback has something to log */
        boolean at(int stage, String what, InstrumentationState state) {
            boolean logs = (observed >> stage & 1) != 0;
            if (logs) {
                current().log(name + " " + what + " state=" + state);
            }
            if (stage == abortAt) {
                throw new AbortExecutionException(name + " aborts at " + what);
            }
            if (stage == failAt) {
                throw new IllegalStateException(name + " fails at " + what);
            }
            return logs;
        }

        <T> InstrumentationContext<T> context(int stage, String what, InstrumentationState state) {
            if (!at(stage, what, state)) {
                return stage % 2 == 0 ? null : SimpleInstrumentationContext.noOp();
            }
            return new InstrumentationContext<>() {
                @Override
                public void onDispatched() {
                    current().log(name + " " + what + " dispatched");
                }

                @Override
                public void onCompleted(T result, Throwable t) {
                    completed(what, result, t);
                    if (contextKind == stage) {
                        throw new IllegalStateException(name + " context fails at " + what);
                    }
                }
            };
        }

        void completed(String what, Object result, Throwable t) {
            String shown = result instanceof ExecutionResult executionResult ? executionResult.isDataPresent() + "/" + executionResult.getErrors().size() + "/" + executionResult.getExtensions()
                    : result instanceof Map || result instanceof List ? String.valueOf(result) : result == null ? "null" : result.getClass().getSimpleName();
            current().log(name + " " + what + " completed " + shown.replaceAll("@[0-9a-f]+", "@") + " " + chain(t));
        }

        @Override
        public CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
            at(0, "createState " + show(parameters.getExecutionInput().getExecutionId()), null);
            return switch (stateKind) {
                case 0 -> null;
                case 1 -> CompletableFuture.completedFuture(null);
                case 2, 3 -> current().later(new Name(name));
                case 4 -> current().random.nextInt(4) == 0 ? CompletableFuture.failedFuture(new IllegalStateException(name + " state failed")) : null;
                default -> current().ready(new Name(name));
            };
        }

        @Override
        public InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            return context(1, "execution " + show(parameters.getExecutionInput().getExecutionId()) + " " + parameters.getOperation() + parameters.getVariables(), state);
        }

        @Override
        public InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            return context(2, "parse " + parameters.getQuery().length(), state);
        }

        @Override
        public InstrumentationContext<List<ValidationError>> beginValidation(InstrumentationValidationParameters parameters, InstrumentationState state) {
            return context(3, "validation " + parameters.getDocument().getDefinitions().size() + parameters.getVariables(), state);
        }

        @Override
        public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
            return context(4, "operation", state);
        }

        @Override
        public InstrumentationContext<Void> beginReactiveResults(InstrumentationReactiveResultsParameters parameters, InstrumentationState state) {
            return context(5, "reactive " + parameters.getResultType(), state);
        }

        @Override
        public ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            InstrumentationContext<ExecutionResult> context = context(6, "strategy", state);
            if (context == null || context == SimpleInstrumentationContext.<ExecutionResult>noOp()) {
                return context == null ? null : ExecutionStrategyInstrumentationContext.NOOP;
            }
            return new ExecutionStrategyInstrumentationContext() {
                @Override
                public void onDispatched() {
                    context.onDispatched();
                }

                @Override
                public void onCompleted(ExecutionResult result, Throwable t) {
                    context.onCompleted(result, t);
                }

                @Override
                public void onFieldValuesInfo(List<graphql.execution.FieldValueInfo> fields) {
                    current().log(name + " strategy fields " + fields.size());
                }

                @Override
                public void onFieldValuesException() {
                    current().log(name + " strategy fields exception");
                }
            };
        }

        @Override
        public ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            InstrumentationContext<Map<String, Object>> context = context(7, "object " + parameters.getExecutionStrategyParameters().getPath(), state);
            if (context == null || context == SimpleInstrumentationContext.<Map<String, Object>>noOp()) {
                return current().random.nextBoolean() ? null : ExecuteObjectInstrumentationContext.NOOP;
            }
            return new ExecuteObjectInstrumentationContext() {
                @Override
                public void onDispatched() {
                    context.onDispatched();
                }

                @Override
                public void onCompleted(Map<String, Object> result, Throwable t) {
                    context.onCompleted(result, t);
                }

                @Override
                public void onFieldValuesInfo(List<graphql.execution.FieldValueInfo> fields) {
                    current().log(name + " object fields " + fields.size());
                }
            };
        }

        @Override
        public InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return context(8, "deferred " + parameters.getField().getName(), state);
        }

        @Override
        public InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return context(9, "event " + parameters.getField().getName(), state);
        }

        @Override
        public InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return context(10, "field " + parameters.getExecutionStepInfo().getPath(), state);
        }

        @Override
        public InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            return context(11, "legacy fetch " + parameters.getEnvironment().getExecutionStepInfo().getPath() + " " + parameters.isTrivialDataFetcher(), state);
        }

        @Override
        public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            if ((observed >> 12 & 1) == 0) {
                return Instrumentation.super.beginFieldFetching(parameters, state);
            }
            InstrumentationContext<Object> context = context(12, "fetch " + parameters.getExecutionStepInfo().getPath(), state);
            return new FieldFetchingInstrumentationContext() {
                @Override
                public void onDispatched() {
                    context.onDispatched();
                }

                @Override
                public void onFetchedValue(Object fetchedValue) {
                    current().log(name + " fetched " + (fetchedValue == null ? null : fetchedValue.getClass().getSimpleName()));
                }

                @Override
                public void onExceptionHandled(DataFetcherResult<Object> result) {
                    current().log(name + " handled " + result.getErrors().size());
                }

                @Override
                public void onCompleted(Object result, Throwable t) {
                    context.onCompleted(result, t);
                }
            };
        }

        @Override
        public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            return context(13, "complete " + parameters.getExecutionStepInfo().getPath(), state);
        }

        @Override
        public InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            return context(14, "complete list " + parameters.getExecutionStepInfo().getPath(), state);
        }

        @Override
        public ExecutionInput instrumentExecutionInput(ExecutionInput executionInput, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            at(15, "input", state);
            return switch (changeKind) {
                case 0 -> executionInput.transform(b -> b.query("{ hello items { id } }"));
                case 1 -> executionInput.transform(b -> b.variables(Map.of("k", 8)));
                case 2 -> executionInput.transform(b -> b.executionId(ExecutionId.from("changed")));
                case 3 -> executionInput.transform(b -> b.root("other root").localContext("changed local").extensions(Map.of("changed", 1)));
                default -> executionInput;
            };
        }

        @Override
        public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            at(16, "document " + documentAndVariables.getVariables(), state);
            return changeKind == 4 ? documentAndVariables.transform(b -> b.variables(Map.of("k", 6, "s", true))) : documentAndVariables;
        }

        @Override
        public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            at(17, "schema", state);
            return schema;
        }

        @Override
        public ExecutionContext instrumentExecutionContext(ExecutionContext executionContext, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            at(18, "context " + show(executionContext.getExecutionId()), state);
            return changeKind == 5 ? executionContext.transform(b -> b.root("context root")) : executionContext;
        }

        @Override
        public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            at(19, "fetcher " + parameters.getField().getName(), state);
            return changeKind == 6 ? environment -> {
                current().log(name + " wrapped fetch");
                return dataFetcher.get(environment);
            } : dataFetcher;
        }

        @Override
        public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            at(20, "result " + executionResult.getErrors().size() + " " + executionResult.getExtensions(), state);
            return switch (resultKind) {
                case 0 -> current().ready(executionResult.transform(b -> b.addExtension(name, "was here")));
                case 1 -> current().later(executionResult.transform(b -> b.addError(error(name + " added"))));
                case 3 -> current().random.nextInt(6) == 0 ? null : CompletableFuture.completedFuture(executionResult);
                case 2 -> current().random.nextInt(4) == 0 ? CompletableFuture.failedFuture(new IllegalStateException(name + " result failed")) : CompletableFuture.completedFuture(executionResult);
                default -> current().ready(executionResult);
            };
        }
    }

    public record Item(String id) {
        public String getName() {
            return "name " + id;
        }

        public String getBad() {
            throw new IllegalStateException("bad property of " + id);
        }
    }

    static Item item(Object key) {
        return new Item(String.valueOf(key));
    }

    static String next(Object id, int step) {
        return String.valueOf((Integer.parseInt(String.valueOf(id)) * 3 + step) % 11);
    }

    static List<Object> friends(Object id) {
        return Arrays.asList(item(next(id, 1)), item(next(id, 2)), null, item(next(id, 1)));
    }

    /** Sometimes a value, sometimes a completed future, sometimes one that completes later */
    static Object maybeLater(Object value) {
        Case current = current();
        return switch (current.random.nextInt(current.asyncEvery) == 0 ? 2 : current.random.nextInt(2)) {
            case 0 -> value;
            case 1 -> CompletableFuture.completedFuture(value);
            default -> current.later(value);
        };
    }

    static Object load(DataFetchingEnvironment environment, String loader, Object key) {
        DataLoader<Object, Object> dataLoader = environment.getDataLoader(loader);
        if (dataLoader == null) {
            return loader.equals("friends") ? friends(key) : item(key);
        }
        return dataLoader.load(key);
    }

    static String dump(DataFetchingEnvironment e) {
        return "source=" + e.getSource() + " args=" + e.getArguments() + e.containsArgument("x") + e.getArgument("x") + e.getArgumentOrDefault("y", "none") + " context=" + e.<Object>getContext().getClass().getSimpleName()
                + " gql=" + e.getGraphQlContext().get("missing") + " local=" + e.getLocalContext() + " root=" + e.getRoot() + " def=" + e.getFieldDefinition().getName() + " fields=" + e.getFields().size() + e.getField().getAlias()
                + e.getMergedField().getResultKey() + " type=" + graphql.schema.GraphQLTypeUtil.simplePrint(e.getFieldType()) + " parent=" + ((GraphQLObjectType) e.getParentType()).getName() + " schema=" + (e.getGraphQLSchema() == SCHEMA)
                + " fragments=" + e.getFragmentsByName() + " id=" + show(e.getExecutionId()) + " selection=" + e.getSelectionSet().getFields().size() + " step=" + e.getExecutionStepInfo().getPath()
                + " registry=" + new TreeMap<>(e.getDataLoaderRegistry().getDataLoadersMap()).keySet() + " locale=" + e.getLocale() + " op=" + e.getOperationDefinition().getOperation() + " doc=" + e.getDocument().getDefinitions().size()
                + " vars=" + new TreeMap<>(e.getVariables()) + " directives=" + e.getQueryDirectives().getImmediateDirectivesByName() + " level=" + ((DataFetchingEnvironmentImpl) e).getLevel() + " loader=" + (e.getDataLoader("nope") == null);
    }

    private static GraphQLSchema schema() {
        Map<String, BiFunction<DataFetchingEnvironment, Case, Object>> query = new LinkedHashMap<>();
        query.put("hello", (e, c) -> maybeLater("hi " + e.getArgument("a") + e.getArgument("b")));
        query.put("item", (e, c) -> maybeLater(item(5)));
        query.put("items", (e, c) -> maybeLater(IntStream.range(0, 4).mapToObj(RequestCases::item).toList()));
        query.put("boom", (e, c) -> {
            throw new IllegalStateException("boom");
        });
        query.put("nn", (e, c) -> maybeLater(null));
        query.put("ext", (e, c) -> {
            ExtensionsBuilder extensions = e.getGraphQlContext().get(ExtensionsBuilder.class);
            extensions.addValue("ext", Map.of("a", 1)).addValue("ext", Map.of("b", 2)).addValue("n", null);
            return "ext " + extensions.getChangeCount();
        });
        query.put("dump", (e, c) -> {
            DataFetchingEnvironment copy = DataFetchingEnvironmentImpl.newDataFetchingEnvironment(e).build();
            DataFetchingEnvironment changed = DataFetchingEnvironmentImpl.newDataFetchingEnvironment(e).source("changed").arguments(Map.of("x", 5)).localContext("lc").root("r2").context("c2").variables(Map.of("v", 1)).build();
            DataFetchingEnvironment again = DataFetchingEnvironmentImpl.newDataFetchingEnvironment(changed).executionId(ExecutionId.from("again")).build();
            return dump(e) + "\n" + dump(e).equals(dump(copy)) + "\n" + dump(changed) + "\n" + dump(again);
        });
        query.put("loaded", (e, c) -> load(e, "items", e.getArgument("k")));
        query.put("viaMany", (e, c) -> {
            DataLoader<Object, Object> loader = e.getDataLoader("items");
            return loader == null ? null : loader.loadMany(e.<List<Object>>getArgument("k"));
        });
        query.put("result", (e, c) -> maybeLater(DataFetcherResult.newResult().data(item(1)).error(error("with result")).localContext("lc").extensions(Map.of("r", 1)).build()));
        query.put("node", (e, c) -> maybeLater(item(2)));
        query.put("cancel", (e, c) -> {
            c.input.cancel();
            return "cancelled";
        });
        query.put("slow", (e, c) -> c.later("slow"));

        Map<String, BiFunction<DataFetchingEnvironment, Case, Object>> item = new LinkedHashMap<>();
        item.put("parent", (e, c) -> load(e, "parents", next(e.<Item>getSource().id(), 0)));
        item.put("friends", (e, c) -> load(e, "friends", e.<Item>getSource().id()));
        item.put("sync", (e, c) -> maybeLater(item(next(e.<Item>getSource().id(), 4))));
        item.put("syncs", (e, c) -> maybeLater(friends(e.<Item>getSource().id())));
        item.put("need", (e, c) -> maybeLater(c.random.nextBoolean() ? "needed" : null));
        item.put("chained", (e, c) -> {
            DataLoader<Object, Object> parents = e.getDataLoader("parents");
            DataLoader<Object, Object> items = e.getDataLoader("items");
            // only a chaining or exhausted dispatch gets to the second load, otherwise this hangs, which both builds have to agree on
            return parents == null ? null : parents.load(e.<Item>getSource().id()).thenCompose(parent -> items.load(next(((Item) parent).id(), 5)));
        });

        Map<String, BiFunction<DataFetchingEnvironment, Case, Object>> mutation = new LinkedHashMap<>();
        mutation.put("add", (e, c) -> maybeLater(item(6)));
        mutation.put("addLoaded", (e, c) -> load(e, "items", e.getArgument("k")));
        Map<String, BiFunction<DataFetchingEnvironment, Case, Object>> subscription = new LinkedHashMap<>();
        subscription.put("events", (e, c) -> (Publisher<Object>) subscriber -> subscriber.onSubscribe(new Subscription() {
            int sent;

            @Override
            public void request(long n) {
                if (sent++ == 0) {
                    subscriber.onNext(item(1));
                    subscriber.onNext(item(4));
                    subscriber.onComplete();
                }
            }

            @Override
            public void cancel() {
            }
        }));

        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetchers(logged("Query", query)))
                .type("Mutation", type -> type.dataFetchers(logged("Mutation", mutation)))
                .type("Subscription", type -> type.dataFetchers(logged("Subscription", subscription)))
                .type("Item", type -> type.dataFetchers(logged("Item", item)))
                .type("Node", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Item")))
                .build();
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
    }

    private static Map<String, DataFetcher> logged(String type, Map<String, BiFunction<DataFetchingEnvironment, Case, Object>> fetchers) {
        Map<String, DataFetcher> result = new LinkedHashMap<>();
        fetchers.forEach((name, fetcher) -> result.put(name, environment -> {
            Case current = current();
            current.log("fetch " + environment.getExecutionStepInfo().getPath() + " local=" + environment.getLocalContext());
            return fetcher.apply(environment, current);
        }));
        return result;
    }
}

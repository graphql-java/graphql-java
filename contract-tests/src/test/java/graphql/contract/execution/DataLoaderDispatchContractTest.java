package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.CountingDispatchRegistry;
import graphql.contract.helper.FailDispatchCompletion;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class DataLoaderDispatchContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/data-loader-dispatch-documents.yaml");
    private static final String LOADER_SDL = DOCUMENTS.text("loader-sdl");
    private static final String NESTED_SDL = DOCUMENTS.text("nested-sdl");

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"one fetcher", "two fetchers"})
    public void exhaustedDispatchBatchesEveryLoaderInvocationBeforeFetchingFinishes(String scenario) {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        var graphQL = ContractSchema.graphQL(LOADER_SDL, pairWiring("Query"));
        boolean one = scenario.equals("one fetcher");
        String operation = one ? DOCUMENTS.text("exhausted-dispatch-batches-every-loader-invocation-before-fetching-finishes-query") : DOCUMENTS.text("exhausted-dispatch-batches-every-loader-invocation-before-fetching-finishes-query-2");
        var expected = one ? Map.of("first", "first") : Map.of("first", "first", "second", "second");
        var requestedKeys = one ? List.of("first") : List.of("first", "second");

        var result = await(graphQL.executeAsync(request(operation, registry(batches), true)));

        verifyData(result, expected);
        assertThat(batches).containsExactly(requestedKeys);
    }

    @Test
    public void exhaustedDispatchReinitializesForEverySerialMutationField() {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        var graphQL = ContractSchema.graphQL(LOADER_SDL, pairWiring("Mutation"));
        var request = request(DOCUMENTS.text("exhausted-dispatch-reinitializes-for-every-serial-mutation-field-query"), registry(batches), true);

        var result = await(graphQL.executeAsync(request));

        verifyData(result, Map.of("first", "first", "second", "second"));
        assertThat(batches).containsExactly(List.of("first"), List.of("second"));
    }

    @Test
    public void exhaustedDispatchWaitsForTheCompletionOfAnAsynchronousListToQueueItsChildren() {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        CompletableFuture<List<String>> source = new CompletableFuture<>();
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("nodes", env -> source))
                .type("Node", node -> node.dataFetcher("name", env -> env.<String, String>getDataLoader("names").load(env.getSource())))
                .build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("exhausted-dispatch-waits-for-the-completion-of-an-asynchronous-list-to-queue-its-children-schema"), wiring);
        var input = request(DOCUMENTS.text("exhausted-dispatch-waits-for-the-completion-of-an-asynchronous-list-to-queue-its-children-query"), registry(batches), true);

        var pending = graphQL.executeAsync(input);
        assertThat(batches).isEmpty();
        source.complete(List.of("alpha", "beta"));
        var result = await(pending);

        verifyData(result, Map.of("nodes", List.of(Map.of("name", "alpha"), Map.of("name", "beta"))));
        assertThat(batches).containsExactly(List.of("alpha", "beta"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"first dispatch", "next dispatch during completion"})
    public void exhaustedDispatchDrainsEveryKeyQueuedConcurrently(String scenario) throws InterruptedException {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        List<String> keys = IntStream.range(0, 8).mapToObj(index -> "key" + index).toList();
        boolean withFirstBatch = scenario.equals("next dispatch during completion");
        CountDownLatch ready = new CountDownLatch(keys.size());
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch queued = new CountDownLatch(keys.size());
        var firstBatch = new CompletableFuture<List<String>>();
        var executor = Executors.newFixedThreadPool(keys.size());
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("first", env -> env.<String, String>getDataLoader("names").load("first"))
                        .dataFetcher("value", env -> {
                            String key = env.getArgument("key");
                            var loader = env.<String, String>getDataLoader("names");
                            return CompletableFuture.supplyAsync(() -> queueLoad(loader::load, key, ready, start, queued), executor)
                                    .thenCompose(Function.identity());
                        })).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("exhausted-dispatch-drains-every-key-queued-concurrently-schema"), wiring);
        var registry = new DataLoaderRegistry().register("names", DataLoaderFactory.<String, String>newDataLoader(batch -> {
            batches.add(List.copyOf(batch));
            return batch.equals(List.of("first")) ? firstBatch : CompletableFuture.completedFuture(batch);
        }));
        String selections = keys.stream().map(key -> key + ": value(key: \"" + key + "\")").collect(Collectors.joining(" "));
        String query = DOCUMENTS.text("exhausted-dispatch-drains-every-key-queued-concurrently-query") + (withFirstBatch ? "first " : "") + selections + DOCUMENTS.text("exhausted-dispatch-drains-every-key-queued-concurrently-query-2");

        try {
            var pending = graphQL.executeAsync(request(query, registry, true));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(queued.await(5, TimeUnit.SECONDS)).isTrue();
            if (withFirstBatch) {
                assertThat(batches).containsExactly(List.of("first"));
                firstBatch.complete(List.of("first"));
            }
            var result = await(pending);

            assertThat(result.getErrors()).isEmpty();
            var expected = keys.stream().collect(Collectors.toMap(Function.identity(), Function.identity()));
            if (withFirstBatch) {
                expected.put("first", "first");
                assertThat(batches).hasSize(2);
            }
            assertThat(result.<Map<String, Object>>getData()).containsExactlyInAnyOrderEntriesOf(expected);
            assertThat(batches.stream().flatMap(List::stream).toList()).containsExactlyInAnyOrderElementsOf(expected.keySet());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private static CompletableFuture<String> queueLoad(Function<String, CompletableFuture<String>> load, String key,
                                                        CountDownLatch ready, CountDownLatch start, CountDownLatch queued) {
        ready.countDown();
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out before loading " + key);
            }
            return load.apply(key);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        } finally {
            queued.countDown();
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"successive completions", "concurrent completions"})
    public void perLevelDispatchProcessesAReadyLevelOnlyOnce(String scenario) {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        var left = new CompletableFuture<String>();
        var right = new CompletableFuture<String>();
        var registry = new CountingDispatchRegistry();
        registry.register("names", DataLoaderFactory.<String, String>newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys);
        }));
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("nodes", env -> List.of("left", "right")))
                .type("Node", node -> node.dataFetcher("child", env -> "left".equals(env.getSource()) ? left : right))
                .type("Child", child -> child.dataFetcher("name", env -> env.<String, String>getDataLoader("names").load(env.getSource())))
                .build();
        var graphQL = ContractSchema.graphQL(NESTED_SDL, wiring);
        var input = request(DOCUMENTS.text("per-level-dispatch-processes-a-ready-level-only-once-query"), registry, false);

        var pending = graphQL.executeAsync(input);
        completeSiblings(left, right, scenario.equals("concurrent completions"));
        var result = await(pending);

        verifyData(result, Map.of("nodes", List.of(
                Map.of("child", Map.of("name", "left")), Map.of("child", Map.of("name", "right")))));
        assertThat(batches).singleElement().satisfies(batch -> assertThat(batch).containsExactlyInAnyOrder("left", "right"));
        assertThat(registry.getDispatchCount()).isEqualTo(4);
    }

    private static void completeSiblings(CompletableFuture<String> left, CompletableFuture<String> right, boolean concurrent) {
        if (!concurrent) {
            left.complete("left");
            right.complete("right");
            return;
        }
        var executor = Executors.newFixedThreadPool(2);
        var release = new CompletableFuture<Void>();
        try {
            var leftTask = release.thenRunAsync(() -> left.complete("left"), executor);
            var rightTask = release.thenRunAsync(() -> right.complete("right"), executor);
            release.complete(null);
            CompletableFuture.allOf(leftTask, rightTask).orTimeout(5, TimeUnit.SECONDS).join();
        } finally {
            executor.shutdownNow();
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"nested object", "root strategy"})
    public void perLevelDispatchCompletesItsBookkeepingWhenACompletionCallbackThrows(String scenario) throws ReflectiveOperationException {
        boolean nested = scenario.equals("nested object");
        var fieldValue = new CompletableFuture<String>();
        var failure = new IllegalStateException("field values callback failed");
        var instrumentation = new FailDispatchCompletion(nested, failure);
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("node", env -> Map.of()).dataFetcher("name", env -> fieldValue))
                .type("Node", child -> child.dataFetcher("name", env -> fieldValue)).build();
        var graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("per-level-dispatch-completes-its-bookkeeping-when-a-completion-callback-throws-schema"), wiring)
                .instrumentation(instrumentation).build();
        String query = nested ? DOCUMENTS.text("per-level-dispatch-completes-its-bookkeeping-when-a-completion-callback-throws-query") : DOCUMENTS.text("per-level-dispatch-completes-its-bookkeeping-when-a-completion-callback-throws-query-2");
        var input = request(query, new DataLoaderRegistry(), false);

        var pending = graphQL.executeAsync(input);
        fieldValue.complete("field");
        var reported = executionFailure(pending);

        assertThat(reported).hasRootCause(failure);
        assertThat(instrumentation.getFailureCallbacks()).isEqualTo(1);
        assertThat(instrumentation.getCompletionCount(nested ? 1 : 0)).isEqualTo(2);
    }

    private static CompletionException executionFailure(CompletableFuture<ExecutionResult> pending) {
        try {
            await(pending);
            return null;
        } catch (CompletionException failure) {
            return failure;
        }
    }

    private static ExecutionInput request(String operation, DataLoaderRegistry registry, boolean exhausted) {
        var request = ExecutionInput.newExecutionInput(operation).dataLoaderRegistry(registry);
        GraphQL.unusualConfiguration(request).dataloaderConfig().enableDataLoaderExhaustedDispatching(exhausted)
                .enableDataLoaderChaining(false);
        return request.build();
    }

    private static RuntimeWiring pairWiring(String typeName) {
        return RuntimeWiring.newRuntimeWiring().type(typeName, type -> type
                .dataFetcher("first", env -> env.<String, String>getDataLoader("names").load("first"))
                .dataFetcher("second", env -> env.<String, String>getDataLoader("names").load("second"))).build();
    }

    private static DataLoaderRegistry registry(List<List<String>> batches) {
        return new DataLoaderRegistry().register("names", DataLoaderFactory.<String, String>newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys);
        }));
    }

    private static ExecutionResult await(CompletableFuture<ExecutionResult> result) {
        return result.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static void verifyData(ExecutionResult result, Map<String, ?> expected) {
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.<Map<String, Object>>getData()).containsExactlyInAnyOrderEntriesOf(expected);
    }
}

package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.AsyncUserValueCache;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ReplaceDataLoaderRegistry;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderOptions;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class DataLoaderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/data-loader-documents.yaml");
    private static final String FRIENDS = DOCUMENTS.text("friends");
    private static final String CHARACTER_SCHEMA = DOCUMENTS.text("character-schema");
    private static final String DROID = "R2-D2";
    private static final String LUKE = "Luke Skywalker";
    private static final String HAN = "Han Solo";
    private static final String LEIA = "Leia Organa";
    private static final String C3PO = "C-3PO";
    private static final Map<String, List<String>> CHARACTER_FRIENDS = Map.of(
            DROID, List.of(LUKE, HAN, LEIA),
            LUKE, List.of(HAN, LEIA, C3PO, DROID),
            HAN, List.of(LUKE, LEIA, DROID),
            LEIA, List.of(LUKE, HAN, C3PO, DROID));

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void unusedLoaderRegistryDoesNotBlockAnAsyncQuery(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        DataLoaderRegistry registry = new DataLoaderRegistry().register("unused", DataLoaderFactory.newDataLoader(keys -> {
            batches.incrementAndGet();
            return CompletableFuture.completedFuture(keys);
        }));
        GraphQL graphQL = ContractSchema.graphQL(CHARACTER_SCHEMA, RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("unused-loader-registry-does-not-block-an-async-query-query"))
                .root(Map.of("hero", Map.of("name", DROID))).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("hero", Map.of("name", DROID)));
        assertThat(batches).hasValue(0);
    }

    @Test
    public void inputInstrumentationCanReplaceTheRegistryBeforeDispatch() {
        DataLoaderRegistry initial = new DataLoaderRegistry();
        DataLoaderRegistry replacement = characterRegistry(new AtomicInteger(), new AtomicInteger());
        GraphQL graphQL = ContractSchema.graphQLBuilder(CHARACTER_SCHEMA, characterWiring(new AtomicInteger()))
                .instrumentation(new ChainedInstrumentation(List.of(new ReplaceDataLoaderRegistry(initial, replacement))))
                .build();
        ExecutionInput input = ExecutionInput.newExecutionInput(FRIENDS).dataLoaderRegistry(initial).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("hero", expectedCharacter(DROID, 2)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void serialQueryStrategyStillDispatchesAtEachLevel(String dispatch) {
        GraphQL graphQL = ContractSchema.graphQLBuilder(CHARACTER_SCHEMA, characterWiring(new AtomicInteger()))
                .queryExecutionStrategy(new AsyncSerialExecutionStrategy()).build();
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(FRIENDS)
                .dataLoaderRegistry(characterRegistry(new AtomicInteger(), new AtomicInteger()));
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("hero", expectedCharacter(DROID, 2)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void nestedListsBatchOneTimePerLevelAndReuseCharacters(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        AtomicInteger keys = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(CHARACTER_SCHEMA, characterWiring(calls));
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(FRIENDS)
                .dataLoaderRegistry(characterRegistry(batches, keys));
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("hero", expectedCharacter(DROID, 2)));
        assertThat(batches).hasValue(3);
        assertThat(keys).hasValue(5);
        assertThat(calls).hasValue(15);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void aliasedRootFieldsShareCachedBatchKeys(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        AtomicInteger keys = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(CHARACTER_SCHEMA, characterWiring(calls));
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("aliased-root-fields-share-cached-batch-keys-query")).dataLoaderRegistry(characterRegistry(batches, keys));
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        Map<String, Object> expected = expectedCharacter(DROID, 1);
        assertSuccessfulData(result, Map.of("arToo", expected, "tinBox", expected));
        assertThat(batches).hasValue(2);
        assertThat(keys).hasValue(4);
        assertThat(calls).hasValue(8);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void aFetcherCanObtainAndUseALoaderLazily(String dispatch) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("a-fetcher-can-obtain-and-use-a-loader-lazily-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("field", constantLoaderFetcher())).build());
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("a-fetcher-can-obtain-and-use-a-loader-lazily-query")).dataLoaderRegistry(echoRegistry());
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("field", "working as expected"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void deepAsyncFieldsResolveWithAnExplicitEmptyRegistry(String dispatch) {
        int depth = 50;
        String query = DOCUMENTS.text("deep-async-fields-resolve-with-an-explicit-empty-registry-query") + DOCUMENTS.text("deep-async-fields-resolve-with-an-explicit-empty-registry-query-2").repeat(depth) + "__typename" + DOCUMENTS.text("deep-async-fields-resolve-with-an-explicit-empty-registry-query-3").repeat(depth + 1);
        Map<String, Object> expected = Map.of("__typename", "Query");
        for (int level = 0; level < depth; level++) {
            expected = Map.of("self", expected);
        }
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("deep-async-fields-resolve-with-an-explicit-empty-registry-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("self", environment -> CompletableFuture.supplyAsync(Map::of)))
                .build());
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(query).dataLoaderRegistry(new DataLoaderRegistry());
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void subscriptionEventsResolveFieldsThatUseADataLoader(String dispatch) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Subscription", type -> type.dataFetcher("onSub", environment -> singleEvent()))
                .type("Event", type -> type.dataFetcher("x", constantLoaderFetcher()).dataFetcher("y", constantLoaderFetcher()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("subscription-events-resolve-fields-that-use-a-data-loader-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-events-resolve-fields-that-use-a-data-loader-query"))
                .dataLoaderRegistry(echoRegistry());
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> publisher = result.getData();
        assertThat(CollectingSubscriber.collect(publisher)).singleElement().satisfies(event ->
                assertSuccessfulData(event, Map.of("onSub", Map.of("x", "working as expected", "y", "working as expected"))));
    }

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("deferredShopQueries")
    public void batchesLoaderFieldsAcrossDeferredShopSelections(
            String scenario, String dispatch, String query, Map<String, Object> initialData,
            List<Map<String, Object>> expectedPatches, List<Integer> departmentCounts, Integer productCount) {
        AtomicInteger departmentBatches = new AtomicInteger();
        AtomicInteger productBatches = new AtomicInteger();
        CompletableFuture<List<Map<String, Object>>> shops = new CompletableFuture<>();
        CompletableFuture<List<Map<String, Object>>> expensiveShops = new CompletableFuture<>();
        GraphQL graphQL = deferredShopGraphQL(shops, expensiveShops);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(query)
                .dataLoaderRegistry(shopRegistry(departmentBatches, productBatches));
        configureDispatch(request, dispatch);
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        shops.complete(numberedSources("shop", "Shop"));
        expensiveShops.complete(numberedSources("exshop", "ExShop"));
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        List<Map<String, Object>> patches = deferredLoaderPatches(result, initialData, expectedPatches.size());
        assertThat(patches).containsExactlyInAnyOrderElementsOf(expectedPatches);
        if (departmentCounts != null) {
            assertThat(departmentBatches.get()).isIn(departmentCounts);
            assertThat(productBatches).hasValue(productCount);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void nestedDeferredPatchesDispatchChainedLoadsAfterAnInitialBatch(String dispatch) {
        AtomicReference<List<String>> petBatch = new AtomicReference<>();
        CompletableFuture<String> pendingAddressLoad = new CompletableFuture<>();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("petNames", DataLoaderFactory.<String, String>newDataLoader(keys -> {
                    petBatch.set(List.copyOf(keys));
                    return CompletableFuture.completedFuture(keys.stream().map(key -> "Pet " + suffix(key)).toList());
                }))
                .register("addresses", DataLoaderFactory.<String, String>newDataLoader(keys ->
                        CompletableFuture.completedFuture(keys.stream().map(key -> "Address " + suffix(key)).toList())));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("pets", environment -> numberedSources("pet", "Pet")))
                .type("Pet", pet -> pet.dataFetcher("name", environment ->
                        environment.<String, String>getDataLoader("petNames").load(sourceId(environment)))
                        .dataFetcher("owner", environment -> {
                            int id = suffix(sourceId(environment));
                            return Map.of("id", "owner-" + id, "name", "Owner " + id);
                        }))
                .type("Owner", owner -> owner.dataFetcher("address", environment -> {
                    String id = sourceId(environment);
                    var addresses = environment.<String, String>getDataLoader("addresses");
                    return pendingAddressLoad.thenCompose(ignored -> addresses.load(id))
                            .thenCompose(ignored -> addresses.load(id));
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("nested-deferred-patches-dispatch-chained-loads-after-an-initial-batch-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("nested-deferred-patches-dispatch-chained-loads-after-an-initial-batch-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        Map<String, Object> initial = Map.of("pets", List.of(Map.of("name", "Pet 1"), Map.of("name", "Pet 2"), Map.of("name", "Pet 3")));
        IncrementalExecutionResult incremental = assertInitialLoaderPayload(result, initial);
        CollectingSubscriber<DelayedIncrementalPartialResult> subscriber = new CollectingSubscriber<>();
        incremental.getIncrementalItemPublisher().subscribe(subscriber);
        pendingAddressLoad.complete("lookup");
        List<Map<String, Object>> patches = deferredPayloads(subscriber.awaitItems(), 6);

        assertThat(petBatch.get()).containsExactly("pet-1", "pet-2", "pet-3");
        assertThat(patches).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 3).boxed().flatMap(id -> Stream.of(
                loaderPatch(List.of("pets", id - 1), Map.of("owner", Map.of("name", "Owner " + id))),
                loaderPatch(List.of("pets", id - 1, "owner"), Map.of("address", "Address " + id)))).toList());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void chainingDispatchesASecondBatchOnTheSameLoader(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("names", DataLoaderFactory.<String, String>newDataLoader(keys -> {
                    batches.incrementAndGet();
                    assertThat(keys).hasSize(2);
                    return CompletableFuture.supplyAsync(() -> List.of("Luna", "Tiger"));
                }));
        GraphQL graphQL = chainedNamesGraphQL(CompletableFuture.completedFuture(null));
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("chaining-dispatches-a-second-batch-on-the-same-loader-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("dogName", "Luna", "catName", "Tiger"));
        assertThat(batches).hasValue(2);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void separateLoadersDispatchAgainForADelayedSibling(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        CompletableFuture<String> immediate = new CompletableFuture<>();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("first", decoratedLoader("Luna", "", batches))
                .register("second", decoratedLoader("Skipper", "", batches))
                .register("friends", DataLoaderFactory.<String, String>newDataLoader(keys -> {
                    assertThat(keys).hasSize(1);
                    batches.incrementAndGet();
                    return CompletableFuture.supplyAsync(() -> keys.stream().map(key -> "friends" + key).toList());
                }));
        CompletableFuture<Void> startSibling = new CompletableFuture<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("hello", environment -> loadFriends(environment, "").whenComplete((value, error) -> {
                    if (error == null) {
                        immediate.complete(value);
                    } else {
                        immediate.completeExceptionally(error);
                    }
                }))
                .dataFetcher("helloDelayed", environment ->
                        startSibling.thenCompose(ignored -> loadFriends(environment, "-delayed")))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("separate-loaders-dispatch-again-for-a-delayed-sibling-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("separate-loaders-dispatch-again-for-a-delayed-sibling-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        String firstValue = immediate.orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(pending.isDone()).isFalse();
        startSibling.complete(null);
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(firstValue).isEqualTo("friendsLunakey1Skipperkey2");
        assertSuccessfulData(result, Map.of("hello", firstValue, "helloDelayed", "friendsLunakey1-delayedSkipperkey2-delayed"));
        assertThat(batches).hasValue(6);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void aChainedLoadCanBeCombinedWithUnrelatedFutures(String dispatch) {
        AtomicInteger firstBatches = new AtomicInteger();
        AtomicInteger secondBatches = new AtomicInteger();
        CompletableFuture<String> firstOther = new CompletableFuture<>();
        CompletableFuture<String> secondOther = new CompletableFuture<>();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("first", decoratedLoader("", "-batchloader1", firstBatches))
                .register("second", decoratedLoader("", "-batchloader2", secondBatches));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("foo", environment ->
                environment.<String, String>getDataLoader("first").load("start").thenCompose(first -> {
                    CompletableFuture<String> second = environment.<String, String>getDataLoader("second").load(first)
                            .thenApply(value -> value + "-apply");
                    return firstOther.thenCombine(secondOther, (left, right) -> first + "-" + left + "-" + right)
                            .thenCombine(second, (prefix, value) -> prefix + "-" + value);
                }))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("a-chained-load-can-be-combined-with-unrelated-futures-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("a-chained-load-can-be-combined-with-unrelated-futures-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        firstOther.complete("otherCF1");
        secondOther.complete("otherCF2");
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result,
                Map.of("foo", "start-batchloader1-otherCF1-otherCF2-start-batchloader1-batchloader2-apply"));
        assertThat(firstBatches).hasValue(1);
        assertThat(secondBatches).hasValue(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void aDelayedSecondLoadDispatchesAfterAnImmediateSibling(String dispatch) {
        List<List<String>> batches = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> startDog = new CompletableFuture<>();
        CompletableFuture<Void> catDispatched = new CompletableFuture<>();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("names", DataLoaderFactory.<String, String>newDataLoader(keys -> {
                    batches.add(List.copyOf(keys));
                    if (keys.equals(List.of("Tiger1"))) {
                        catDispatched.complete(null);
                    }
                    return CompletableFuture.completedFuture(keys.stream().map(DataLoaderContractTest::advanceName).toList());
                }));
        GraphQL graphQL = chainedNamesGraphQL(startDog);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("chaining-dispatches-a-second-batch-on-the-same-loader-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        catDispatched.orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(pending.isDone()).isFalse();
        startDog.complete(null);
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("dogName", "Luna2", "catName", "Tiger2"));
        assertThat(batches).containsExactly(List.of("Luna0", "Tiger0"), List.of("Tiger1"), List.of("Luna1"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void bothAsynchronousFetchersCanIntroduceTheirFirstLoadLater(String dispatch) {
        AtomicInteger batches = new AtomicInteger();
        CompletableFuture<String> foo = new CompletableFuture<>();
        CompletableFuture<String> bar = new CompletableFuture<>();
        DataLoaderRegistry registry = new DataLoaderRegistry().register("later", DataLoaderFactory.newDataLoader(keys -> {
            batches.incrementAndGet();
            return CompletableFuture.supplyAsync(() -> keys);
        }));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("foo", environment -> foo.thenCompose(environment.<String, String>getDataLoader("later")::load))
                .dataFetcher("bar", environment -> bar.thenCompose(environment.<String, String>getDataLoader("later")::load)))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("both-asynchronous-fetchers-can-introduce-their-first-load-later-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("both-asynchronous-fetchers-can-introduce-their-first-load-later-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        foo.complete("fooFirstValue");
        bar.complete("barFirstValue");
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("foo", "fooFirstValue", "bar", "barFirstValue"));
        assertThat(batches.get()).isIn(1, 2);
    }

    @Test
    public void defaultDispatchLeavesTheSecondChainedBatchQueued() throws InterruptedException {
        AtomicInteger batches = new AtomicInteger();
        CountDownLatch chainedLoads = new CountDownLatch(2);
        CompletableFuture<List<String>> firstBatch = new CompletableFuture<>();
        DataLoader<String, String> loader = DataLoaderFactory.newDataLoader(keys -> {
            if (batches.incrementAndGet() == 1) {
                return firstBatch;
            }
            return CompletableFuture.completedFuture(keys);
        });
        GraphQL graphQL = chainedNamesGraphQL(CompletableFuture.completedFuture(null), chainedLoads::countDown);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("chaining-dispatches-a-second-batch-on-the-same-loader-query"))
                .dataLoaderRegistry(new DataLoaderRegistry().register("names", loader)).build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        firstBatch.complete(List.of("Luna", "Tiger"));

        assertThat(chainedLoads.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(pending.isDone()).isFalse();
        assertThat(batches).hasValue(1);
        pending.cancel(true);
    }

    @Test
    public void enablingBothDispatchModesFailsTheRequest() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("enabling-both-dispatch-modes-fails-the-request-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("enabling-both-dispatch-modes-fails-the-request-query")).dataLoaderRegistry(new DataLoaderRegistry());
        GraphQL.unusualConfiguration(request).dataloaderConfig()
                .enableDataLoaderChaining(true).enableDataLoaderExhaustedDispatching(true);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        Throwable failure = pending.handle((result, error) -> error).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(failure).hasRootCauseMessage("enabling data loader chaining and exhausted dispatching at the same time ambiguous");
    }

    @Test
    public void asynchronousValueCacheServesHitsAndDispatchesMisses() {
        List<String> missed = new CopyOnWriteArrayList<>();
        DataLoaderOptions options = DataLoaderOptions.newOptions().setValueCache(new AsyncUserValueCache())
                .setCachingEnabled(true).build();
        DataLoaderRegistry registry = new DataLoaderRegistry().register("users", DataLoaderFactory
                .<String, Map<String, String>>newDataLoader(keys -> {
                    missed.addAll(keys);
                    return CompletableFuture.supplyAsync(() -> keys.stream().map(key -> Map.of("id", key, "name", key + "Name")).toList());
                }, options));
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("asynchronous-value-cache-serves-hits-and-dispatches-misses-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("user", environment ->
                        environment.<String, Map<String, String>>getDataLoader("users").load(environment.getArgument("id")))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("asynchronous-value-cache-serves-hits-and-dispatches-misses-query")).dataLoaderRegistry(registry).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("a", Map.of("id", "cachedA", "name", "cachedAName"),
                "b", Map.of("id", "b", "name", "bName"), "c", Map.of("id", "c", "name", "cName")));
        assertThat(missed).containsExactlyInAnyOrder("b", "c");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void concurrentNestedListsWithSmallLoaderBatchesFinishEveryRequest(String dispatch) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("listArtists", environment ->
                        namedConnection("artist", environment.getArgument("limit"))))
                .type("Artist", artist -> artist.dataFetcher("albums", connectionLoader("albums")))
                .type("Album", album -> album.dataFetcher("songs", connectionLoader("songs"))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("concurrent-nested-lists-with-small-loader-batches-finish-every-request-schema"), wiring);
        String query = DOCUMENTS.text("concurrent-nested-lists-with-small-loader-batches-finish-every-request-query");
        ExecutorService executor = new ThreadPoolExecutor(15, 15, 0, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        List<CompletableFuture<ExecutionResult>> operations = new ArrayList<>();
        try {
            for (int requestIndex = 0; requestIndex < 50; requestIndex++) {
                DataLoaderRegistry registry = new DataLoaderRegistry()
                        .register("albums", batchingConnections("album", executor))
                        .register("songs", batchingConnections("song", executor));
                ExecutionInput.Builder request = ExecutionInput.newExecutionInput(query).dataLoaderRegistry(registry);
                configureDispatch(request, dispatch);
                operations.add(graphQL.executeAsync(request.build()));
            }
            CompletableFuture.allOf(operations.toArray(CompletableFuture<?>[]::new)).orTimeout(20, TimeUnit.SECONDS).join();
        } finally {
            executor.shutdownNow();
        }

        Map<String, Object> expected = expectedArtists();
        assertThat(operations).allSatisfy(operation -> assertSuccessfulData(operation.join(), expected));
    }

    @Test
    public void aFailedListElementAndAThrowingHandlerDoNotBlockSiblingLoads() {
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("person", integerLoader(id -> Map.of("id", id, "companyId", id + 200)))
                .register("company", integerLoader(id -> Map.of("id", id)));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("products", environment -> List.of(Map.of("id", 0), Map.of("id", 1))))
                .type("Product", product -> product.dataFetcher("suppliedBy", environment -> {
                    Map<String, Integer> source = environment.getSource();
                    return environment.<Integer, Map<String, Object>>getDataLoader("person").load(source.get("id"))
                            .thenApply(person -> {
                                if (person.get("id").equals(0)) {
                                    throw new IllegalStateException("Failure in suppliedByDF for person with ID == 0.");
                                }
                                return person;
                            });
                }))
                .type("Person", person -> person.dataFetcher("company", integerSourceLoader("company", "companyId"))).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("a-failed-list-element-and-a-throwing-handler-do-not-block-sibling-loads-schema"), wiring).queryExecutionStrategy(new AsyncExecutionStrategy(parameters -> {
                    throw (RuntimeException) parameters.getException();
                })).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("a-failed-list-element-and-a-throwing-handler-do-not-block-sibling-loads-query"))
                .dataLoaderRegistry(registry).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).isNotEmpty().anySatisfy(error -> {
            assertThat(error.getPath()).containsExactly("products", 0, "suppliedBy");
            assertThat(error.getMessage()).contains("Failure in suppliedByDF for person with ID == 0.");
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void multithreadedSiblingAndNestedLoadersDoNotDispatchTheSameKeyTwice(String dispatch) {
        Set<String> relatedKeys = ConcurrentHashMap.newKeySet();
        Set<String> otherKeys = ConcurrentHashMap.newKeySet();
        DataLoaderRegistry registry = new DataLoaderRegistry().register("related", todoLoader(relatedKeys))
                .register("related2", todoLoader(otherKeys));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("getTodos", environment ->
                        IntStream.rangeClosed(1, 5).mapToObj(id -> Map.of("id", Integer.toString(id))).toList()))
                .type("Todo", todo -> todo.dataFetcher("related", todoFetcher("related"))
                        .dataFetcher("related2", todoFetcher("related2"))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("multithreaded-sibling-and-nested-loaders-do-not-dispatch-the-same-key-twice-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("multithreaded-sibling-and-nested-loaders-do-not-dispatch-the-same-key-twice-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(10, TimeUnit.SECONDS).join();

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, List<Map<String, Object>>>>getData().get("getTodos")).hasSize(5);
        assertThat(relatedKeys).hasSizeGreaterThan(5);
        assertThat(otherKeys).hasSizeGreaterThan(5);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "default"})
    public void fieldTrackingBatchesAllUniqueSuppliersAndCompaniesOnce(String dispatch) {
        List<List<Integer>> people = new CopyOnWriteArrayList<>();
        List<List<Integer>> companies = new CopyOnWriteArrayList<>();
        DataLoaderRegistry registry = new DataLoaderRegistry()
                .register("person", countingLoader(people, id -> Map.of("id", id, "name", "Person " + id, "companyId", id + 200)))
                .register("company", countingLoader(companies, id -> Map.of("id", id, "name", "Company " + id)));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("products", environment -> IntStream.range(0, 5)
                        .mapToObj(id -> Map.of("id", id, "name", "Product " + id, "supplier", id + 200,
                                "makers", IntStream.rangeClosed(10001, 10005).map(number -> number * id).boxed().toList()))
                        .toList()))
                .type("Product", product -> product.dataFetcher("suppliedBy", integerSourceLoader("person", "supplier"))
                        .dataFetcher("madeBy", environment -> {
                            Map<String, List<Integer>> source = environment.getSource();
                            return environment.<Integer, Map<String, Object>>getDataLoader("person").loadMany(source.get("makers"));
                        }))
                .type("Person", person -> person.dataFetcher("company", integerSourceLoader("company", "companyId"))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("field-tracking-batches-all-unique-suppliers-and-companies-once-schema"), wiring);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-tracking-batches-all-unique-suppliers-and-companies-once-query")).dataLoaderRegistry(registry);
        configureDispatch(request, dispatch);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, List<Map<String, Object>>>>getData().get("products")).hasSize(5);
        assertThat(people).singleElement().satisfies(keys -> assertThat(keys).hasSize(26).doesNotHaveDuplicates());
        assertThat(companies).singleElement().satisfies(keys -> assertThat(keys).hasSize(26).doesNotHaveDuplicates());
    }

    private static Map<String, Object> namedConnection(String kind, int limit) {
        return Map.of("nextToken", kind + "-next", "items", IntStream.rangeClosed(1, limit)
                .mapToObj(number -> Map.of("id", kind + "-" + number, "name", kind + "-" + number, "title", kind + "-" + number))
                .toList());
    }

    private static DataFetcher<?> connectionLoader(String name) {
        return environment -> environment.<DataFetchingEnvironment, Map<String, Object>>getDataLoader(name).load(environment);
    }

    private static DataLoader<DataFetchingEnvironment, Map<String, Object>> batchingConnections(String kind,
                                                                                               ExecutorService executor) {
        return DataLoaderFactory.newDataLoader(keys -> CompletableFuture.supplyAsync(() -> keys.stream()
                        .map(key -> namedConnection(kind, key.getArgument("limit"))).toList(), executor),
                DataLoaderOptions.newOptions().setMaxBatchSize(5).build());
    }

    private static Map<String, Object> expectedArtists() {
        Map<String, Object> songs = Map.of("nextToken", "song-next", "items",
                IntStream.rangeClosed(1, 5).mapToObj(number -> Map.of("title", "song-" + number)).toList());
        List<Map<String, Object>> albums = IntStream.rangeClosed(1, 200)
                .mapToObj(number -> Map.<String, Object>of("title", "album-" + number, "songs", songs)).toList();
        return Map.of("listArtists", Map.of("items", List.of(Map.of("name", "artist-1", "albums", Map.of("items", albums)))));
    }

    private static DataLoader<String, Map<String, String>> todoLoader(Set<String> dispatched) {
        return DataLoaderFactory.newDataLoader(keys -> CompletableFuture.supplyAsync(() -> keys.stream().map(key -> {
            assertThat(dispatched.add(key)).as("key %s is dispatched once", key).isTrue();
            return Map.of("id", "r" + key);
        }).toList()));
    }

    private static DataFetcher<?> todoFetcher(String name) {
        return environment -> environment.<String, Map<String, String>>getDataLoader(name).load(sourceId(environment));
    }

    private static DataLoader<Integer, Map<String, Object>> integerLoader(Function<Integer, Map<String, Object>> values) {
        return DataLoaderFactory.newDataLoader(keys -> CompletableFuture.supplyAsync(() -> keys.stream().map(values).toList()));
    }

    private static DataLoader<Integer, Map<String, Object>> countingLoader(List<List<Integer>> batches,
                                                                          Function<Integer, Map<String, Object>> values) {
        return DataLoaderFactory.newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.supplyAsync(() -> keys.stream().map(values).toList());
        });
    }

    private static DataFetcher<?> integerSourceLoader(String loader, String field) {
        return environment -> {
            Map<String, Integer> source = environment.getSource();
            return environment.<Integer, Map<String, Object>>getDataLoader(loader).load(source.get(field));
        };
    }

    private static GraphQL chainedNamesGraphQL(CompletableFuture<Void> startDog) {
        return chainedNamesGraphQL(startDog, () -> {});
    }

    private static GraphQL chainedNamesGraphQL(CompletableFuture<Void> startDog, Runnable chainedLoad) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("dogName", chainedNameFetcher("Luna0", startDog, chainedLoad))
                .dataFetcher("catName", chainedNameFetcher("Tiger0", CompletableFuture.completedFuture(null), chainedLoad)))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("chained-names-graph-ql-schema"), wiring);
    }

    private static DataFetcher<?> chainedNameFetcher(String key, CompletableFuture<Void> start, Runnable chainedLoad) {
        return environment -> {
            DataLoader<String, String> loader = environment.getDataLoader("names");
            return loader.load(key).thenCompose(name -> start.thenCompose(ignored -> {
                CompletableFuture<String> future = loader.load(name);
                chainedLoad.run();
                return future;
            }));
        };
    }

    private static DataLoader<String, String> decoratedLoader(String prefix, String suffix, AtomicInteger batches) {
        return DataLoaderFactory.newDataLoader(keys -> {
            assertThat(keys).hasSize(1);
            batches.incrementAndGet();
            return CompletableFuture.supplyAsync(() -> keys.stream().map(key -> prefix + key + suffix).toList());
        });
    }

    private static CompletableFuture<String> loadFriends(DataFetchingEnvironment environment, String suffix) {
        CompletableFuture<String> first = environment.<String, String>getDataLoader("first").load("key1" + suffix);
        CompletableFuture<String> second = environment.<String, String>getDataLoader("second").load("key2" + suffix);
        return first.thenCombine(second, String::concat).thenCompose(environment.<String, String>getDataLoader("friends")::load);
    }

    private static String advanceName(String key) {
        int digitIndex = key.length() - 1;
        return key.substring(0, digitIndex) + (Character.digit(key.charAt(digitIndex), 10) + 1);
    }

    private static Stream<Arguments> deferredShopQueries() {
        List<Map<String, Object>> shops = numberedSources("shop", "Shop");
        List<Map<String, Object>> namedDepartments = IntStream.rangeClosed(1, 3)
                .mapToObj(shop -> Map.<String, Object>of("departments", selectedDepartments(shop, false, false))).toList();
        List<Map<String, Object>> namesAndDepartments = IntStream.rangeClosed(1, 3)
                .mapToObj(shop -> Map.<String, Object>of("id", "shop-" + shop, "name", "Shop " + shop,
                        "departments", selectedDepartments(shop, false, false))).toList();
        return Stream.of("chaining", "exhausted", "default").flatMap(dispatch -> Stream.of(
                Arguments.of("one deferred selection", dispatch, DOCUMENTS.text("deferred-shop-queries-query"), Map.of("shops", shops), shopDepartmentPatches(false), List.of(3), 3),
                Arguments.of("two fields in the same fragment", dispatch, DOCUMENTS.text("deferred-shop-queries-query-2"), Map.of("shops", IntStream.rangeClosed(1, 3).mapToObj(id -> Map.of("id", "shop-" + id)).toList()),
                        IntStream.rangeClosed(1, 3).mapToObj(id -> loaderPatch(List.of("shops", id - 1),
                                Map.of("name", "Shop " + id, "departments", selectedDepartments(id, false, false)))).toList(),
                        List.of(3), 0),
                Arguments.of("nested loader selections", dispatch, DOCUMENTS.text("deferred-shop-queries-query-3"), Map.of("shops", shops), shopDepartmentPatches(true), List.of(3), 9),
                Arguments.of("root field alongside a loaded list", dispatch, DOCUMENTS.text("deferred-shop-queries-query-4"), Map.of("shops", namedDepartments), List.of(loaderPatch(List.of(),
                                Map.of("expensiveShops", IntStream.rangeClosed(1, 3)
                                        .mapToObj(id -> Map.of("name", "ExShop " + id)).toList()))), List.of(1), 0),
                expensiveShopQuery(dispatch),
                Arguments.of("separate labeled loader fragments", dispatch, DOCUMENTS.text("deferred-shop-queries-query-5"), Map.of("shops", shops), IntStream.rangeClosed(1, 3).boxed()
                        .flatMap(id -> Stream.of(
                                labeledShopPatch(id, "deferred1", "departments"),
                                labeledShopPatch(id, "deferred2", "expensiveDepartments"))).toList(), null, null),
                Arguments.of("immediate and deferred loader fields", dispatch, DOCUMENTS.text("deferred-shop-queries-query-6"), Map.of("shops", namesAndDepartments), IntStream.rangeClosed(1, 3)
                        .mapToObj(id -> labeledShopPatch(id, "deferred1", "expensiveDepartments")).toList(), null, null)));
    }

    private static Arguments expensiveShopQuery(String dispatch) {
        String query = DOCUMENTS.text("expensive-shop-query");
        List<Map<String, Object>> shops = namedShopsWithProducts("Shop ");
        List<Map<String, Object>> expensiveShops = namedShopsWithProducts("ExShop ");
        List<Map<String, Object>> patches = Stream.of("shops", "expensiveShops")
                .flatMap(root -> IntStream.rangeClosed(1, 3).boxed().flatMap(shop -> expensiveShopPatches(root, shop))).toList();
        List<Integer> expectedDepartmentCounts = "exhausted".equals(dispatch) ? List.of(1, 2) : List.of(1);
        return Arguments.of("multiple nested loader fragments", dispatch, query,
                Map.of("shops", shops, "expensiveShops", expensiveShops), patches, expectedDepartmentCounts, 1);
    }

    private static List<Map<String, Object>> namedShopsWithProducts(String prefix) {
        return IntStream.rangeClosed(1, 3).mapToObj(shop ->
                Map.<String, Object>of("name", prefix + shop, "departments", selectedDepartments(shop, false, true))).toList();
    }

    private static Stream<Map<String, Object>> expensiveShopPatches(String root, int shop) {
        Map<String, Object> departments = loaderPatch(List.of(root, shop - 1),
                Map.of("expensiveDepartments", selectedDepartments(shop, false, true)));
        return Stream.concat(Stream.of(departments), Stream.of("departments", "expensiveDepartments")
                .flatMap(field -> IntStream.range(0, 3).mapToObj(index -> loaderPatch(
                        List.of(root, shop - 1, field, index),
                        Map.of("expensiveProducts", List.of(Map.of("name", "Product " + departmentNumber(shop, index))))))));
    }

    private static Map<String, Object> labeledShopPatch(int shop, String label, String field) {
        return Map.of("path", List.of("shops", shop - 1), "label", label,
                "data", Map.of(field, selectedDepartments(shop, false, false)));
    }

    private static List<Map<String, Object>> shopDepartmentPatches(boolean nestedProducts) {
        return IntStream.rangeClosed(1, 3).boxed().flatMap(shop -> {
            Map<String, Object> departments = loaderPatch(List.of("shops", shop - 1),
                    Map.of("departments", selectedDepartments(shop, true, !nestedProducts)));
            if (!nestedProducts) {
                return Stream.of(departments);
            }
            return Stream.concat(Stream.of(departments), IntStream.range(0, 3).mapToObj(index ->
                    loaderPatch(List.of("shops", shop - 1, "departments", index),
                            Map.of("products", List.of(selectedProduct(departmentNumber(shop, index), true))))));
        }).toList();
    }

    private static List<Map<String, Object>> numberedSources(String prefix, String display) {
        return IntStream.rangeClosed(1, 3).mapToObj(id ->
                Map.<String, Object>of("id", prefix + "-" + id, "name", display + " " + id)).toList();
    }

    private static List<Map<String, Object>> selectedDepartments(int shop, boolean ids, boolean products) {
        return IntStream.range(0, 3).mapToObj(index -> {
            int department = departmentNumber(shop, index);
            Map<String, Object> selected = new LinkedHashMap<>();
            selected.put("name", "Department " + department);
            if (ids) {
                selected.put("id", "department-" + department);
            }
            if (products) {
                selected.put("products", List.of(selectedProduct(department, ids)));
            }
            return selected;
        }).toList();
    }

    private static Map<String, Object> selectedProduct(int product, boolean ids) {
        if (ids) {
            return Map.of("id", "product-" + product, "name", "Product " + product);
        }
        return Map.of("name", "Product " + product);
    }

    private static int departmentNumber(int shop, int index) {
        return 3 * (shop - 1) + index + 1;
    }

    private static int suffix(String id) {
        return Integer.parseInt(id.substring(id.lastIndexOf('-') + 1));
    }

    private static String sourceId(DataFetchingEnvironment environment) {
        Map<String, String> source = environment.getSource();
        return source.get("id");
    }

    private static GraphQL deferredShopGraphQL(CompletableFuture<List<Map<String, Object>>> shops,
                                               CompletableFuture<List<Map<String, Object>>> expensiveShops) {
        return ContractSchema.graphQL(DOCUMENTS.text("deferred-shop-graph-ql-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query
                        .dataFetcher("shops", environment -> shops)
                        .dataFetcher("expensiveShops", environment -> expensiveShops))
                .type("Shop", shop -> shop.dataFetcher("departments", listLoader("departments"))
                        .dataFetcher("expensiveDepartments", listLoader("departments")))
                .type("Department", department -> department.dataFetcher("products", listLoader("products"))
                        .dataFetcher("expensiveProducts", listLoader("products"))).build());
    }

    private static DataFetcher<?> listLoader(String name) {
        return environment -> environment.<String, List<Map<String, Object>>>getDataLoader(name).load(sourceId(environment));
    }

    private static DataLoaderRegistry shopRegistry(AtomicInteger departmentBatches, AtomicInteger productBatches) {
        return new DataLoaderRegistry()
                .register("departments", DataLoaderFactory.<String, List<Map<String, Object>>>newDataLoader(ids -> {
                    departmentBatches.incrementAndGet();
                    return CompletableFuture.completedFuture(ids.stream()
                            .map(id -> selectedDepartments(suffix(id), true, false)).toList());
                }))
                .register("products", DataLoaderFactory.<String, List<Map<String, Object>>>newDataLoader(ids -> {
                    productBatches.incrementAndGet();
                    return CompletableFuture.completedFuture(ids.stream()
                            .map(id -> List.of(selectedProduct(suffix(id), true))).toList());
                }));
    }

    private static Map<String, Object> loaderPatch(List<?> path, Map<String, Object> data) {
        return Map.of("path", path, "data", data);
    }

    private static IncrementalExecutionResult assertInitialLoaderPayload(ExecutionResult result, Map<String, Object> data) {
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification()).isEqualTo(Map.of("data", data, "hasNext", true));
        return (IncrementalExecutionResult) result;
    }

    private static List<Map<String, Object>> deferredLoaderPatches(
            ExecutionResult result, Map<String, Object> data, int expectedCount) {
        IncrementalExecutionResult incremental = assertInitialLoaderPayload(result, data);
        return deferredPayloads(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher()), expectedCount);
    }

    private static List<Map<String, Object>> deferredPayloads(
            List<DelayedIncrementalPartialResult> frames, int expectedCount) {
        List<Boolean> continuation = IntStream.range(0, expectedCount)
                .mapToObj(index -> index < expectedCount - 1).toList();
        assertThat(frames).extracting(DelayedIncrementalPartialResult::hasNext).containsExactlyElementsOf(continuation);
        assertThat(frames).allSatisfy(frame -> assertThat(frame.getIncremental()).hasSize(1));
        return frames.stream().map(frame -> frame.getIncremental().get(0).toSpecification()).toList();
    }

    private static void configureDispatch(ExecutionInput.Builder request, String dispatch) {
        GraphQL.unusualConfiguration(request).dataloaderConfig()
                .enableDataLoaderChaining("chaining".equals(dispatch))
                .enableDataLoaderExhaustedDispatching("exhausted".equals(dispatch));
    }

    private static RuntimeWiring characterWiring(AtomicInteger calls) {
        return RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hero", environment -> {
                    calls.incrementAndGet();
                    return environment.<String, Map<String, Object>>getDataLoader("character").load(DROID);
                }))
                .type("Character", character -> character.dataFetcher("friends", environment -> {
                    Map<String, String> source = environment.getSource();
                    List<String> names = CHARACTER_FRIENDS.get(source.get("name"));
                    calls.addAndGet(names.size());
                    return environment.<String, Map<String, Object>>getDataLoader("character").loadMany(names);
                }))
                .build();
    }

    private static DataLoaderRegistry characterRegistry(AtomicInteger batches, AtomicInteger keys) {
        return new DataLoaderRegistry().register("character", DataLoaderFactory.<String, Map<String, Object>>newDataLoader(names -> {
            batches.incrementAndGet();
            keys.addAndGet(names.size());
            return CompletableFuture.supplyAsync(() -> names.stream().map(name -> Map.<String, Object>of("name", name)).toList());
        }));
    }

    private static Map<String, Object> expectedCharacter(String name, int depth) {
        if (depth == 0) {
            return Map.of("name", name);
        }
        return Map.of("name", name, "friends",
                CHARACTER_FRIENDS.get(name).stream().map(friend -> expectedCharacter(friend, depth - 1)).toList());
    }

    private static DataLoaderRegistry echoRegistry() {
        return new DataLoaderRegistry().register("echo", DataLoaderFactory.newDataLoader("echo",
                keys -> CompletableFuture.supplyAsync(() -> keys)));
    }

    private static DataFetcher<?> constantLoaderFetcher() {
        return environment -> environment.<String, String>getDataLoader("echo").load("working as expected");
    }

    private static Flow.Publisher<Map<String, String>> singleEvent() {
        return subscriber -> {
            try (SubmissionPublisher<Map<String, String>> publisher = new SubmissionPublisher<>(Runnable::run, 1)) {
                publisher.subscribe(subscriber);
                publisher.submit(Map.of("x", "X", "y", "Y"));
            }
        };
    }
}

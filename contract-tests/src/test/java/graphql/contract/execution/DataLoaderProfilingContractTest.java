package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.ProfilerResult;
import graphql.ProfilerResult.DispatchEvent;
import graphql.ProfilerResult.DispatchEventType;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.ProfilerResult.DispatchEventType.CHAINED_DELAYED_DISPATCH;
import static graphql.ProfilerResult.DispatchEventType.DELAYED_DISPATCH;
import static graphql.ProfilerResult.DispatchEventType.LEVEL_STRATEGY_DISPATCH;
import static graphql.ProfilerResult.DispatchEventType.MANUAL_DISPATCH;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class DataLoaderProfilingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/data-loader-profiling-documents.yaml");
    private static final Map<String, String> FIRST_RESULTS = Map.of("Key1", "Luna", "Key2", "Tiger");

    @Test
    @Disabled("Manual DataLoader dispatch profiling is unavailable for performance reasons")
    public void recordsManualDataLoaderDispatch() {
        AtomicInteger batches = new AtomicInteger();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("dog", environment -> {
            DataLoader<String, String> loader = environment.getDataLoader("name");
            var pendingName = loader.load("Key1");
            loader.dispatch();
            return pendingName;
        })).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("records-manual-data-loader-dispatch-schema"), wiring);
        var input = request(DOCUMENTS.text("records-manual-data-loader-dispatch-query"), batches);

        var result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("dog", "Luna"));
        assertThat(batches).hasValue(1);
        assertDispatch(profile(input).getDispatchEvents().get(0), MANUAL_DISPATCH);
    }

    @Test
    @Disabled("Full DataLoader invocation profiling is unavailable for performance reasons")
    public void recordsAllCachedDataLoaderLoads() {
        AtomicInteger batches = new AtomicInteger();
        DataFetcher<CompletableFuture<String>> cachedLoad = environment -> {
            DataLoader<String, String> loader = environment.getDataLoader("name");
            return loader.load("Key1").thenCompose(ignored -> loader.load("Key1"));
        };
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("dog", cachedLoad))
                .type("Dog", dog -> dog.dataFetcher("name", cachedLoad)).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("records-all-cached-data-loader-loads-schema"), wiring);
        var input = request(DOCUMENTS.text("records-all-cached-data-loader-loads-query"), batches);

        var result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("dog", Map.of("name", "Luna")));
        assertThat(batches).hasValue(1);
        assertThat(profile(input).getDataLoaderLoadInvocations()).containsEntry("name", 4);
        assertDispatch(profile(input).getDispatchEvents().get(0), LEVEL_STRATEGY_DISPATCH);
    }

    @Test
    @Disabled("Full DataLoader invocation profiling is unavailable for performance reasons")
    public void recordsImmediateAndDelayedChainedDataLoaderUsage() {
        AtomicInteger batches = new AtomicInteger();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("dogName", environment -> chain(environment.getDataLoader("name"), "Key1"))
                .dataFetcher("catName", environment -> CompletableFuture.supplyAsync(() -> "Key2",
                        CompletableFuture.delayedExecutor(1500, TimeUnit.MILLISECONDS))
                        .thenCompose(key -> chain(environment.getDataLoader("name"), key)))).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("records-immediate-and-delayed-chained-data-loader-usage-schema"), wiring);
        var input = request(DOCUMENTS.text("records-immediate-and-delayed-chained-data-loader-usage-query"), batches);

        var result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("dogName", "Luna", "catName", "Tiger"));
        assertThat(batches).hasValue(4);
        var profile = profile(input);
        assertThat(profile.isDataLoaderChainingEnabled()).isTrue();
        assertThat(profile.getDataLoaderLoadInvocations()).isEqualTo(Map.of("name", 4));
        var dispatches = profile.getDispatchEvents();
        assertThat(dispatches).hasSize(4);
        assertDispatch(dispatches.get(0), LEVEL_STRATEGY_DISPATCH);
        assertDispatch(dispatches.get(2), DELAYED_DISPATCH);
        assertDispatch(dispatches.get(3), CHAINED_DELAYED_DISPATCH);
    }

    private static CompletableFuture<String> chain(DataLoader<String, String> loader, String key) {
        return loader.load(key).thenCompose(loader::load);
    }

    private static ExecutionInput request(String query, AtomicInteger batches) {
        DataLoader<String, String> loader = DataLoaderFactory.newDataLoader(keys -> CompletableFuture.supplyAsync(() -> {
            batches.incrementAndGet();
            return keys.stream().map(key -> FIRST_RESULTS.getOrDefault(key, key)).toList();
        }));
        var builder = ExecutionInput.newExecutionInput(query).profileExecution(true)
                .dataLoaderRegistry(new DataLoaderRegistry().register("name", loader));
        GraphQL.unusualConfiguration(builder).dataloaderConfig().enableDataLoaderChaining(true);
        return builder.build();
    }

    private static ProfilerResult profile(ExecutionInput input) {
        return input.getGraphQLContext().get(ProfilerResult.PROFILER_CONTEXT_KEY);
    }

    private static void assertDispatch(DispatchEvent event, DispatchEventType type) {
        assertThat(event.getType()).isEqualTo(type);
        assertThat(event.getDataLoaderName()).isEqualTo("name");
        assertThat(event.getLevel()).isEqualTo(1);
        assertThat(event.getKeyCount()).isEqualTo(1);
    }
}

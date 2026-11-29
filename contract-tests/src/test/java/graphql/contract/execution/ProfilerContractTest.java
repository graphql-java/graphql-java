package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.ProfilerResult;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ParseCountingInstrumentation;
import graphql.contract.helper.WrapNamedDataFetcherInstrumentation;
import graphql.execution.ExecutionId;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.language.OperationDefinition.Operation;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static graphql.ProfilerResult.DataFetcherResultType.COMPLETABLE_FUTURE_COMPLETED;
import static graphql.ProfilerResult.DataFetcherResultType.COMPLETABLE_FUTURE_NOT_COMPLETED;
import static graphql.ProfilerResult.DataFetcherResultType.MATERIALIZED;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class ProfilerContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/profiler-documents.yaml");

    private static final String GREETING = DOCUMENTS.text("greeting");

    @Test
    public void profilesASingleFetchedField() {
        GraphQL graphQL = greetingGraphQL().build();
        ExecutionInput input = profiledInput(GREETING).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(profile(input).getFieldsFetched()).containsExactly("/hello");
    }

    @Test
    public void ignoresIntrospectionWhenProfilingOrdinaryFields() {
        GraphQL graphQL = greetingGraphQL().build();
        ExecutionInput input = profiledInput(DOCUMENTS.text("ignores-introspection-when-profiling-ordinary-fields-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).containsEntry("hello", "world");
        assertThat(profile(input).getFieldsFetched()).containsExactly("/hello");
        assertThat(profile(input).getTotalDataFetcherInvocations()).isEqualTo(1);
    }

    @Test
    public void skipsProfilingPureIntrospection() {
        GraphQL graphQL = greetingGraphQL().build();
        ExecutionInput input = profiledInput(DOCUMENTS.text("skips-profiling-pure-introspection-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).containsKey("__schema");
        assertThat(profile(input).getFieldsFetched()).isEmpty();
        assertThat(profile(input).getTotalDataFetcherInvocations()).isZero();
    }

    @Test
    public void distinguishesCustomTrivialAndWrappedTrivialFetchers() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("dog", environment -> Map.of("name", "Luna", "age", 5))).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("distinguishes-custom-trivial-and-wrapped-trivial-fetchers-schema"), wiring)
                .instrumentation(new WrapNamedDataFetcherInstrumentation()).build();
        ExecutionInput input = profiledInput(DOCUMENTS.text("distinguishes-custom-trivial-and-wrapped-trivial-fetchers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("dog", Map.of("name", "Luna", "age", 5)));
        ProfilerResult profile = profile(input);
        assertThat(profile.getTotalDataFetcherInvocations()).isEqualTo(3);
        assertThat(profile.getTotalTrivialDataFetcherInvocations()).isEqualTo(1);
        assertThat(profile.getTotalCustomDataFetcherInvocations()).isEqualTo(1);
        assertThat(profile.getDataFetcherResultType()).isEqualTo(Map.of("/dog", MATERIALIZED));
    }

    @Test
    public void reportsInstrumentationClassesInChainOrder() {
        ChainedInstrumentation instrumentation = new ChainedInstrumentation(
                new ChainedInstrumentation(new SimplePerformantInstrumentation()),
                new ChainedInstrumentation(new ParseCountingInstrumentation(), new WrapNamedDataFetcherInstrumentation()),
                new SimplePerformantInstrumentation());
        GraphQL graphQL = greetingGraphQL().instrumentation(instrumentation).build();
        ExecutionInput input = profiledInput(GREETING).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(profile(input).getInstrumentationClasses()).containsExactly(SimplePerformantInstrumentation.class.getName(),
                ParseCountingInstrumentation.class.getName(), WrapNamedDataFetcherInstrumentation.class.getName(),
                SimplePerformantInstrumentation.class.getName());
    }

    @Test
    public void aggregatesFetcherInvocationsAcrossListElements() {
        List<Map<String, String>> values = List.of(Map.of("id", "1"), Map.of("id", "2"), Map.of("id", "3"));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("foo", environment -> values))
                .type("Foo", type -> type.dataFetcher("bar", environment -> environment.<Map<String, String>>getSource().get("id")))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("aggregates-fetcher-invocations-across-list-elements-schema"), wiring);
        ExecutionInput input = profiledInput(DOCUMENTS.text("aggregates-fetcher-invocations-across-list-elements-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", List.of(Map.of("id", "1", "bar", "1"), Map.of("id", "2", "bar", "2"),
                Map.of("id", "3", "bar", "3"))));
        ProfilerResult profile = profile(input);
        assertThat(profile.getFieldsFetched()).containsExactlyInAnyOrder("/foo", "/foo/bar", "/foo/id");
        assertThat(profile.getTotalDataFetcherInvocations()).isEqualTo(7);
        assertThat(profile.getTotalCustomDataFetcherInvocations()).isEqualTo(4);
        assertThat(profile.getTotalTrivialDataFetcherInvocations()).isEqualTo(3);
    }

    @Test
    public void separatesTimeRunningTheEngineFromTimeWaitingForFetchers() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("foo", environment -> {
                    Thread.sleep(10);
                    return CompletableFuture.supplyAsync(() -> "1", CompletableFuture.delayedExecutor(510, TimeUnit.MILLISECONDS));
                }))
                .type("Foo", type -> type.dataFetcher("id", environment -> {
                    String source = environment.getSource();
                    return CompletableFuture.supplyAsync(() -> source, CompletableFuture.delayedExecutor(510, TimeUnit.MILLISECONDS));
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("separates-time-running-the-engine-from-time-waiting-for-fetchers-schema"), wiring);
        ExecutionInput input = profiledInput(DOCUMENTS.text("separates-time-running-the-engine-from-time-waiting-for-fetchers-query")).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("foo", Map.of("id", "1")));
        ProfilerResult profile = profile(input);
        assertThat(profile.getTotalExecutionTime()).isGreaterThan(Duration.ofSeconds(1).toNanos());
        assertThat(profile.getEngineTotalRunningTime()).isBetween(Duration.ofMillis(1).toNanos(), Duration.ofMillis(500).toNanos());
    }

    @Test
    public void countsPendingCompletedAndMaterializedFetcherResults() {
        CompletableFuture<List<Map<String, String>>> items = new CompletableFuture<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("foo", environment -> items))
                .type("Foo", type -> type
                        .dataFetcher("name", environment -> CompletableFuture.completedFuture(
                                environment.<Map<String, String>>getSource().get("name")))
                        .dataFetcher("text", environment -> "text")).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("counts-pending-completed-and-materialized-fetcher-results-schema"),
                wiring);
        ExecutionInput input = profiledInput(DOCUMENTS.text("counts-pending-completed-and-materialized-fetcher-results-query"))
                .executionId(ExecutionId.from("myExecutionId")).build();

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        items.complete(List.of(Map.of("id", "1", "name", "foo1"), Map.of("id", "2", "name", "foo2")));
        ExecutionResult result = response.orTimeout(5, TimeUnit.SECONDS).join();

        List<Map<String, String>> expected = List.of(Map.of("id", "1", "name", "foo1", "text", "text"),
                Map.of("id", "2", "name", "foo2", "text", "text"));
        assertSuccessfulData(result, Map.of("foo", expected, "foo2", expected));
        ProfilerResult profile = profile(input);
        assertThat(profile.getTotalDataFetcherInvocations()).isEqualTo(14);
        assertThat(profile.getTotalCustomDataFetcherInvocations()).isEqualTo(10);
        assertThat(profile.getDataFetcherResultType()).isEqualTo(Map.of(
                "/foo", COMPLETABLE_FUTURE_NOT_COMPLETED, "/foo2", COMPLETABLE_FUTURE_NOT_COMPLETED,
                "/foo/name", COMPLETABLE_FUTURE_COMPLETED, "/foo2/name", COMPLETABLE_FUTURE_COMPLETED,
                "/foo/text", MATERIALIZED, "/foo2/text", MATERIALIZED));
        assertThat(profile.shortSummaryMap()).containsEntry("executionId", "myExecutionId")
                .containsEntry("dataFetcherResultTypes", Map.of(
                        "COMPLETABLE_FUTURE_COMPLETED", Map.of("count", 2, "invocations", 4),
                        "COMPLETABLE_FUTURE_NOT_COMPLETED", Map.of("count", 2, "invocations", 2),
                        "MATERIALIZED", Map.of("count", 2, "invocations", 4)));
    }

    @Test
    public void recordsTheOperationNameAndType() {
        GraphQL graphQL = greetingGraphQL().build();
        ExecutionInput input = profiledInput(DOCUMENTS.text("records-the-operation-name-and-type-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(profile(input).getOperationName()).isEqualTo("MyQuery");
        assertThat(profile(input).getOperationType()).isEqualTo(Operation.QUERY);
    }

    private static GraphQL.Builder greetingGraphQL() {
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("greeting-graph-ql-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hello", environment -> "world")).build());
    }

    private static ExecutionInput.Builder profiledInput(String operation) {
        return ExecutionInput.newExecutionInput(operation).profileExecution(true);
    }

    private static ProfilerResult profile(ExecutionInput input) {
        return input.getGraphQLContext().get(ProfilerResult.PROFILER_CONTEXT_KEY);
    }
}

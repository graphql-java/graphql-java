package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.contract.helper.AsyncLifecycleInstrumentation;
import graphql.contract.helper.CancelAtExecutionStage;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.EngineRunningObserver;
import graphql.execution.EngineRunningObserver.RunningState;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.execution.EngineRunningObserver.ENGINE_RUNNING_OBSERVER_KEY;
import static graphql.execution.EngineRunningObserver.RunningState.NOT_RUNNING;
import static graphql.execution.EngineRunningObserver.RunningState.NOT_RUNNING_FINISH;
import static graphql.execution.EngineRunningObserver.RunningState.RUNNING;
import static graphql.execution.EngineRunningObserver.RunningState.RUNNING_START;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class EngineLifecycleContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/engine-lifecycle-documents.yaml");

    private static final String HELLO = DOCUMENTS.text("hello");
    private static final String HELLO_SCHEMA = DOCUMENTS.text("hello-schema");

    @Test
    public void enginePausesWhileThePreparsedProviderIsPending() {
        List<RunningState> states = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        GraphQL graphQL = helloSchema(environment -> "world")
                .preparsedDocumentProvider((input, parseAndValidate) -> gate.thenApply(ignored -> parseAndValidate.apply(input)))
                .build();
        ExecutionInput input = observedInput(HELLO, states);

        CompletableFuture<ExecutionResult> result = graphQL.executeAsync(input);

        assertInitiallyPaused(result, states);
        gate.complete(null);
        assertSuccessfulData(await(result), Map.of("hello", "world"));
        assertThat(states).containsExactly(RUNNING_START, NOT_RUNNING, RUNNING, NOT_RUNNING_FINISH);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"create state", "instrument result"})
    public void enginePausesForAsynchronousInstrumentation(String phase) {
        boolean createsState = phase.equals("create state");
        List<RunningState> states = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        GraphQL graphQL = helloSchema(environment -> "world")
                .instrumentation(new AsyncLifecycleInstrumentation(gate, createsState)).build();
        ExecutionInput input = observedInput(HELLO, states);

        CompletableFuture<ExecutionResult> result = graphQL.executeAsync(input);

        assertInitiallyPaused(result, states);
        gate.complete(null);
        assertSuccessfulData(await(result), Map.of("hello", createsState ? "world" : "world-modified"));
        assertThat(states).containsExactly(RUNNING_START, NOT_RUNNING, RUNNING, NOT_RUNNING_FINISH);
    }

    @Test
    public void synchronousExecutionStartsAndFinishesWithoutPausing() {
        List<RunningState> states = new CopyOnWriteArrayList<>();
        GraphQL graphQL = helloSchema(environment -> "world").build();
        ExecutionInput input = observedInput(HELLO, states);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(states).containsExactly(RUNNING_START, NOT_RUNNING_FINISH);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"direct future", "dependent future"})
    public void enginePausesForOneAsynchronousFetcher(String futureKind) {
        List<RunningState> states = new CopyOnWriteArrayList<>();
        CompletableFuture<String> value = new CompletableFuture<>();
        GraphQL graphQL = helloSchema(environment ->
                futureKind.equals("dependent future") ? value.thenApply(String::toString) : value).build();
        ExecutionInput input = observedInput(HELLO, states);

        CompletableFuture<ExecutionResult> result = graphQL.executeAsync(input);

        assertInitiallyPaused(result, states);
        value.complete("world");
        assertSuccessfulData(await(result), Map.of("hello", "world"));
        assertThat(states).containsExactly(RUNNING_START, NOT_RUNNING, RUNNING, NOT_RUNNING_FINISH);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"root fields", "root and nested fields"})
    public void engineResumesAndPausesWhileOtherFetchersRemainPending(String scenario) {
        List<RunningState> states = new CopyOnWriteArrayList<>();
        boolean nested = scenario.equals("root and nested fields");
        CompletableFuture<String> hello = new CompletableFuture<>();
        CompletableFuture<String> hello2 = new CompletableFuture<>();
        CompletableFuture<String> name = new CompletableFuture<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hello", environment -> hello)
                        .dataFetcher("hello2", environment -> hello2)
                        .dataFetcher("foo", environment -> Map.of())
                        .dataFetcher("someStaticValue", environment -> Map.of("staticValue", "staticValue")))
                .type("Foo", type -> type.dataFetcher("name", environment -> name)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("engine-resumes-and-pauses-while-other-fetchers-remain-pending-schema"), wiring);
        String query = nested ? DOCUMENTS.text("engine-resumes-and-pauses-while-other-fetchers-remain-pending-query") : DOCUMENTS.text("engine-resumes-and-pauses-while-other-fetchers-remain-pending-query-2");
        ExecutionInput input = observedInput(query, states);

        CompletableFuture<ExecutionResult> result = graphQL.executeAsync(input);

        assertInitiallyPaused(result, states);
        states.clear();
        hello.complete("world");
        assertPaused(result, states);
        if (nested) {
            states.clear();
            name.complete("FooName");
            assertPaused(result, states);
        }
        states.clear();
        hello2.complete("world2");
        Map<String, Object> expected = nested
                ? Map.of("hello", "world", "hello2", "world2", "foo", Map.of("name", "FooName"),
                        "someStaticValue", Map.of("staticValue", "staticValue"))
                : Map.of("hello", "world", "hello2", "world2");
        assertSuccessfulData(await(result), expected);
        assertThat(states).containsExactly(RUNNING, NOT_RUNNING_FINISH);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"synchronous fetch error", "asynchronous fetch error"})
    public void enginePausesWhileAnExceptionHandlerIsPending(String scenario) {
        List<RunningState> states = new CopyOnWriteArrayList<>();
        boolean async = scenario.equals("asynchronous fetch error");
        CompletableFuture<String> value = new CompletableFuture<>();
        CompletableFuture<Void> handlerGate = new CompletableFuture<>();
        RuntimeException failure = new RuntimeException("boom");
        GraphQL graphQL = helloSchema(environment -> {
            if (async) {
                return value;
            }
            throw failure;
        }).defaultDataFetcherExceptionHandler(parameters -> handlerGate.thenApply(ignored ->
                DataFetcherExceptionHandlerResult.newResult(GraphqlErrorBuilder.newError(parameters.getDataFetchingEnvironment())
                        .message("recovered").build()).build())).build();
        ExecutionInput input = observedInput(HELLO, states);

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);

        assertInitiallyPaused(response, states);
        if (async) {
            states.clear();
            value.completeExceptionally(failure);
            assertPaused(response, states);
        }
        states.clear();
        handlerGate.complete(null);
        ExecutionResult result = await(response);
        assertThat(result.<Object>getData()).isEqualTo(singletonMap("hello", null));
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo("recovered");
            assertThat(error.getPath()).containsExactly("hello");
        });
        assertThat(states).containsExactly(RUNNING, NOT_RUNNING_FINISH);
    }

    @Test
    public void pendingObjectFetchesCanBeCancelled() {
        CompletableFuture<Map<String, Object>> object = new CompletableFuture<>();
        AtomicInteger childFetches = new AtomicInteger();
        GraphQL graphQL = cancellationGraphQL(environment -> object, environment -> childFetches.incrementAndGet());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("pending-object-fetches-can-be-cancelled-query")).build();

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        input.cancel();
        object.complete(Map.of("value", "too late"));

        assertCancelled(await(response));
        assertThat(childFetches).hasValue(0);
    }

    @ParameterizedTest(name = "{0} ms")
    @ValueSource(ints = {50, 100, 200, 500, 1000})
    public void cancellationSettlesAnExecutionWithPendingNestedFetches(int delayMillis) {
        CompletableFuture<Map<String, Object>> root = new CompletableFuture<>();
        CompletableFuture<String> nested = new CompletableFuture<>();
        AtomicInteger childFetches = new AtomicInteger();
        GraphQL graphQL = cancellationGraphQL(environment -> root, environment -> {
            childFetches.incrementAndGet();
            return nested;
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("pending-object-fetches-can-be-cancelled-query")).build();

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        root.complete(Map.of());
        CompletableFuture<Void> cancellation = CompletableFuture.runAsync(() -> {
            input.cancel();
            nested.complete("released");
        }, CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS));

        assertCancelled(await(response));
        cancellation.orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(childFetches).hasValue(2);
    }

    @Test
    public void cancellationCanBeRequestedAtSpecificExecutionStages() {
        ExecutionInput strategy = ExecutionInput.newExecutionInput(DOCUMENTS.text("cancellation-can-be-requested-at-specific-execution-stages-query")).build();
        ExecutionInput execution = ExecutionInput.newExecutionInput(DOCUMENTS.text("cancellation-can-be-requested-at-specific-execution-stages-query")).build();
        ExecutionInput completion = ExecutionInput.newExecutionInput(DOCUMENTS.text("cancellation-can-be-requested-at-specific-execution-stages-query")).build();
        GraphQL whileStartingStrategy = cancellationWithListener(strategy, "execution strategy");
        GraphQL whileStartingField = cancellationWithListener(execution, "field execution");
        GraphQL whileCompletingField = cancellationWithListener(completion, "field completion");

        ExecutionResult strategyResult = await(whileStartingStrategy.executeAsync(strategy));
        ExecutionResult executionResult = await(whileStartingField.executeAsync(execution));
        ExecutionResult completionResult = await(whileCompletingField.executeAsync(completion));

        assertCancelled(strategyResult);
        assertCancelled(executionResult);
        assertCancelled(completionResult);
    }

    @Test
    public void enablingPartialResultsPreservesOrdinaryAndPreCancelledResults() {
        String query = DOCUMENTS.text("pending-object-fetches-can-be-cancelled-query");
        GraphQL graphQL = cancellationGraphQL(environment -> Map.of(), environment -> "value");
        ExecutionInput normal = partialInput(query);
        ExecutionInput preCancelled = partialInput(query);
        preCancelled.cancel();

        ExecutionResult normalResult = graphQL.execute(normal);
        ExecutionResult cancelledResult = graphQL.execute(preCancelled);

        assertSuccessfulData(normalResult, Map.of("first", Map.of("value", "value"), "second", Map.of("value", "value")));
        assertCancelled(cancelledResult);
    }

    @Test
    public void keepsACompletedObjectWhenItsSiblingIsCancelled() {
        CompletableFuture<Map<String, Object>> slow = new CompletableFuture<>();
        GraphQL graphQL = cancellationGraphQL(
                environment -> environment.getField().getName().equals("first")
                        ? CompletableFuture.completedFuture(Map.of("value", "fast-value")) : slow,
                environment -> environment.<Map<String, Object>>getSource().get("value"));
        ExecutionInput input = partialInput(DOCUMENTS.text("pending-object-fetches-can-be-cancelled-query"));

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        input.cancel();
        slow.complete(Map.of("value", "slow-value"));
        ExecutionResult result = await(response);

        assertCancelled(result);
        assertThat(result.<Map<String, Object>>getData()).containsOnlyKeys("first", "second")
                .containsEntry("first", Map.of("value", "fast-value")).containsEntry("second", null);
    }

    @Test
    public void retainsCompletedFieldsWhenANestedSiblingIsCancelled() {
        CompletableFuture<String> slow = new CompletableFuture<>();
        GraphQL graphQL = partialLists(environment -> slow);
        ExecutionInput input = partialInput(DOCUMENTS.text("retains-completed-fields-when-a-nested-sibling-is-cancelled-query"));

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        input.cancel();
        ExecutionResult result = await(response);

        assertCancelled(result);
        assertThat(result.<Map<String, Map<String, String>>>getData().get("parent")).containsOnlyKeys("fast", "slow")
                .containsEntry("fast", "fast-value").containsEntry("slow", null);
        slow.complete("slow-value");
    }

    @Test
    public void retainsCompletedFieldsInAllListElementsWhenOneIsCancelled() {
        CompletableFuture<String> slow = new CompletableFuture<>();
        GraphQL graphQL = partialLists(environment -> {
            Map<String, String> source = environment.getSource();
            return "0".equals(source.get("id")) ? CompletableFuture.completedFuture("slow-value-0") : slow;
        });
        ExecutionInput input = partialInput(DOCUMENTS.text("retains-completed-fields-in-all-list-elements-when-one-is-cancelled-query"));

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        input.cancel();
        ExecutionResult result = await(response);

        assertCancelled(result);
        List<Map<String, String>> items = result.<Map<String, List<Map<String, String>>>>getData().get("items");
        assertThat(items).satisfiesExactly(
                first -> assertThat(first).isEqualTo(Map.of("fast", "fast-value", "slow", "slow-value-0")),
                second -> assertThat(second).containsOnlyKeys("fast", "slow")
                        .containsEntry("fast", "fast-value").containsEntry("slow", null));
        slow.complete("slow-value-1");
    }

    @Test
    public void discardsGatheredNestedDataWhenCancelledAndPartialResultsAreDisabled() {
        CompletableFuture<String> value = new CompletableFuture<>();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("cancellation-can-be-requested-at-specific-execution-stages-query")).build();
        GraphQL graphQL = cancellationBuilder(environment -> Map.of(), environment -> value)
                .instrumentation(new CancelAtExecutionStage(input, "nested values gathered")).build();

        CompletableFuture<ExecutionResult> response = graphQL.executeAsync(input);
        value.complete("value");
        ExecutionResult result = await(response);

        assertCancelled(result);
        assertThat(result.<Object>getData()).isNull();
    }

    private static GraphQL cancellationWithListener(ExecutionInput input, String stage) {
        return cancellationBuilder(environment -> Map.of(), environment -> "value")
                .instrumentation(new CancelAtExecutionStage(input, stage)).build();
    }

    private static GraphQL cancellationGraphQL(DataFetcher<?> outer, DataFetcher<?> inner) {
        return cancellationBuilder(outer, inner).build();
    }

    private static GraphQL.Builder cancellationBuilder(DataFetcher<?> outer, DataFetcher<?> inner) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("first", outer).dataFetcher("second", outer))
                .type("Inner", type -> type.dataFetcher("value", inner)).build();
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("cancellation-builder-schema"), wiring);
    }

    private static ExecutionInput partialInput(String query) {
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(query);
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(true);
        return builder.build();
    }

    private static GraphQL partialLists(DataFetcher<?> slow) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("parent", environment -> Map.of())
                        .dataFetcher("items", environment -> List.of(Map.of("id", "0"), Map.of("id", "1"))))
                .type("Details", type -> type.dataFetcher("fast", environment -> "fast-value").dataFetcher("slow", slow))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("partial-lists-schema"), wiring);
    }

    private static void assertCancelled(ExecutionResult result) {
        assertThat(result.getErrors()).anySatisfy(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ExecutionAborted);
            assertThat(error.getMessage()).isEqualTo("Execution has been asked to be cancelled");
        });
    }

    private static GraphQL.Builder helloSchema(DataFetcher<?> fetcher) {
        return ContractSchema.graphQLBuilder(HELLO_SCHEMA, RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hello", fetcher)).build());
    }

    private static ExecutionInput observedInput(String query, List<RunningState> states) {
        EngineRunningObserver observer = (id, context, runningState) -> states.add(runningState);
        return ExecutionInput.newExecutionInput(query)
                .graphQLContext(context -> context.put(ENGINE_RUNNING_OBSERVER_KEY, observer)).build();
    }

    private static ExecutionResult await(CompletableFuture<ExecutionResult> result) {
        return result.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static void assertInitiallyPaused(CompletableFuture<ExecutionResult> result, List<RunningState> states) {
        assertThat(result).isNotDone();
        assertThat(states).containsExactly(RUNNING_START, NOT_RUNNING);
    }

    private static void assertPaused(CompletableFuture<ExecutionResult> result, List<RunningState> states) {
        assertThat(result).isNotDone();
        assertThat(states).containsExactly(RUNNING, NOT_RUNNING);
    }
}

package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.BlockingFirstDelivery;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ManualSubscriptionEvents;
import graphql.contract.helper.OperationEventSubscriber;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntFunction;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SubscriptionSignalsContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/subscription-signals-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void orderedDrainReportsFailureBeforeItsOwnCallbackRuns(boolean completionExceptionWithoutCause)
            throws ReflectiveOperationException {
        var source = new ManualSubscriptionEvents<Integer>();
        RuntimeException failure = completionExceptionWithoutCause
                ? new CompletionException("no cause", null) : new IllegalStateException("boom");
        var firstValue = new CompletableFuture<String>();
        var graphQL = graphQL(source, index -> index == 0 ? firstValue : CompletableFuture.completedFuture("one"));
        var input = input(true);

        var result = graphQL.execute(input);

        var downstream = new OperationEventSubscriber<ExecutionResult>(Long.MAX_VALUE);
        events(result).subscribe(downstream);
        source.emit(0);
        source.failFirstMappingWithoutInvokingItsCallback(failure);
        source.emit(1);

        assertThat(downstream.awaitTermination()).isSameAs(failure);
        assertThat(downstream.getValues()).isEmpty();
        assertThat(source.isCancelled()).isTrue();
        firstValue.complete("late");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void upstreamErrorCancelsEveryPendingEventMapping(boolean ordered) throws ReflectiveOperationException {
        var source = new ManualSubscriptionEvents<Integer>();
        var values = List.of(new CompletableFuture<String>(), new CompletableFuture<String>(),
                new CompletableFuture<String>(), new CompletableFuture<String>());
        var failure = new IllegalStateException("Bang");
        var graphQL = graphQL(source, values::get);
        var input = input(ordered);

        var result = graphQL.execute(input);

        var downstream = new OperationEventSubscriber<ExecutionResult>(Long.MAX_VALUE);
        events(result).subscribe(downstream);
        source.emit(0);
        source.emit(1);
        source.emit(2);
        source.emit(3);
        var pending = source.pendingMappings();
        assertThat(pending).hasSize(4).allMatch(mapping -> !mapping.isDone());

        source.fail(failure);

        assertThat(downstream.awaitTermination()).isSameAs(failure);
        assertThat(downstream.getValues()).isEmpty();
        assertThat(pending).allMatch(CompletableFuture::isCancelled);
        assertThat(source.pendingMappings()).isEmpty();
        values.forEach(value -> value.complete("late"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void deliversOnNextSeriallyWhenEventResultsFinishOnDifferentThreads(boolean ordered) throws InterruptedException {
        var source = new ManualSubscriptionEvents<Integer>();
        var values = List.of(new CompletableFuture<String>(), new CompletableFuture<String>());
        var graphQL = graphQL(source, values::get);
        var input = input(ordered);

        var result = graphQL.execute(input);

        var downstream = new BlockingFirstDelivery<ExecutionResult>();
        events(result).subscribe(downstream);
        source.emit(0);
        source.emit(1);
        var first = start(() -> values.get(0).complete("0"));
        assertThat(downstream.firstEntered()).isTrue();
        var second = start(() -> values.get(1).complete("1"));
        try {
            waitForLockOrExit(second);
        } finally {
            downstream.releaseFirst();
        }
        awaitThread(first);
        awaitThread(second);
        source.complete();

        assertThat(downstream.awaitTermination()).isNull();
        assertThat(downstream.maximumActive()).isEqualTo(1);
        assertThat(deliveredValues(downstream.values())).containsExactly("0", "1");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void suppressesSecondEventWhenUpstreamErrorsDuringFirstDelivery(boolean ordered)
            throws InterruptedException, ReflectiveOperationException {
        var source = new ManualSubscriptionEvents<Integer>();
        var values = List.of(new CompletableFuture<String>(), new CompletableFuture<String>());
        var failure = new IllegalStateException("Bang");
        var graphQL = graphQL(source, values::get);
        var input = input(ordered);

        var result = graphQL.execute(input);

        var downstream = new BlockingFirstDelivery<ExecutionResult>();
        events(result).subscribe(downstream);
        source.emit(0);
        source.emit(1);
        var first = start(() -> values.get(0).complete("0"));
        assertThat(downstream.firstEntered()).isTrue();
        var second = start(() -> values.get(1).complete("1"));
        waitForLockOrExit(second);
        var failed = start(() -> source.fail(failure));
        try {
            waitForTerminalState(source);
        } finally {
            downstream.releaseFirst();
        }
        awaitThread(first);
        awaitThread(second);
        awaitThread(failed);

        assertThat(downstream.awaitTermination()).isSameAs(failure);
        assertThat(deliveredValues(downstream.values())).containsExactly("0");
    }

    private static GraphQL graphQL(ManualSubscriptionEvents<Integer> source, IntFunction<CompletableFuture<String>> eventValue) {
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Subscription", type -> type.dataFetcher("event", environment -> source))
                .type("Event", type -> type.dataFetcher("value", environment -> eventValue.apply(environment.getSource())))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("graph-ql-schema"), wiring);
    }

    private static ExecutionInput input(boolean ordered) {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("input-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, ordered)).build();
    }

    private static Publisher<ExecutionResult> events(ExecutionResult result) {
        assertSuccessfulResult(result);
        return result.getData();
    }

    private static List<String> deliveredValues(List<ExecutionResult> events) {
        return events.stream().map(event -> {
            assertSuccessfulResult(event);
            return event.<Map<String, Map<String, String>>>getData().get("event").get("value");
        }).toList();
    }

    private static Thread start(Runnable action) {
        var thread = new Thread(action);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void awaitThread(Thread thread) throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(5));
        assertThat(thread.isAlive()).as("worker joined").isFalse();
    }

    private static void waitForLockOrExit(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.isAlive() && thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertThat(thread.getState()).isIn(Thread.State.WAITING, Thread.State.TERMINATED);
    }

    private static void waitForTerminalState(ManualSubscriptionEvents<?> source) throws ReflectiveOperationException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!source.hasTerminated() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertThat(source.hasTerminated()).isTrue();
    }
}

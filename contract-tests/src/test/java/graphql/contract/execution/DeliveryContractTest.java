package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.TypeMismatchError;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.CountingFlowSubscription;
import graphql.contract.helper.FieldCompletionFailure;
import graphql.contract.helper.InstrumentedSubscription;
import graphql.contract.helper.OperationEventSubscriber;
import graphql.contract.helper.SubscriptionMappingFailure;
import graphql.execution.AbortExecutionException;
import graphql.execution.DataFetcherResult;
import graphql.execution.DataLoaderDispatchStrategy;
import graphql.execution.NonNullableFieldWasNullError;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.reactive.SubscriptionPublisher;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.FlowAdapters;
import org.reactivestreams.Publisher;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class DeliveryContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/delivery-documents.yaml");

    private static final String SUBSCRIPTION_SCHEMA = DOCUMENTS.text("subscription-schema");

    private static final String DEFERRED_QUERY = DOCUMENTS.text("deferred-query");

    private static final String DEFER_POST_SCHEMA = DOCUMENTS.text("defer-post-schema");
    private static final String SUMMARY = "A summary";
    private static final String TEXT = "The full text";
    private static final String NULL_ERROR_MESSAGE = "The field at path '/post/nonNullableError' was declared as a non null type, "
            + "but the code involved in retrieving data has wrongly returned a null value.  The graphql specification requires "
            + "that the parent field be set to null, or if that is non nullable that it bubble up null to its parent and so on. "
            + "The non-nullable type is 'String' within parent type 'Post'";
    private static final Map<String, Object> POST_ID = Map.of("id", "1001");
    private static final Map<String, Object> POST_ID_DATA = Map.of("post", POST_ID);
    private static final List<String> POST_PATH = List.of("post");

    private static final String MESSAGE_FIELDS = DOCUMENTS.text("message-fields");

    // Subscription events

    @Test
    public void sourceReceivesCoercedVariablesAndEverySubscriberReceivesAliasedEvents() {
        AtomicReference<Integer> roomId = new AtomicReference<>();
        GraphQL graphQL = subscriptionGraphQL("message", environment -> {
            roomId.set(environment.getArgument("roomId"));
            return publisher(List.of(Map.of("sender", "Ada", "text", "one"),
                    Map.of("sender", "Grace", "text", "two")));
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("source-receives-coerced-variables-and-every-subscriber-receives-aliased-events-query")).variables(Map.of("room", 123)).build();
        List<Object> expected = List.of(
                Map.of("notification", Map.of("sender", "Ada", "text", "one")),
                Map.of("notification", Map.of("sender", "Grace", "text", "two")));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(roomId.get()).isEqualTo(123);
        Publisher<ExecutionResult> events = result.getData();
        assertThat(events).isNotNull();
        List<ExecutionResult> firstDelivery = CollectingSubscriber.collect(events);
        List<ExecutionResult> secondDelivery = CollectingSubscriber.collect(events);

        assertThat(eventData(firstDelivery)).containsExactlyElementsOf(expected);
        assertThat(eventData(secondDelivery)).containsExactlyElementsOf(expected);
    }

    @Test
    public void subscriptionListEventRequiresAnIterable() {
        GraphQL graphQL = subscriptionGraphQL("messages", environment ->
                publisher(List.of(Map.of("sender", "Ada", "text", "wrong result shape"))));
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("subscription-list-event-requires-an-iterable-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> publisher = result.getData();
        assertThat(publisher).isNotNull();
        List<ExecutionResult> events = CollectingSubscriber.collect(publisher);

        assertThat(events).hasSize(1);
        assertThat(events).flatExtracting(ExecutionResult::getErrors).singleElement()
                .isInstanceOfSatisfying(TypeMismatchError.class, error -> {
                    assertThat(error.getPath()).containsExactly("alias");
                    assertThat(error.getMessage()).endsWith("expected type LIST");
                });
    }

    @Test
    public void sourceFetcherFailureIsReturnedWithTheSubscriptionResponsePath() {
        GraphQL graphQL = subscriptionGraphQL("message", environment -> {
            throw new IllegalStateException("source failed");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("source-fetcher-failure-is-returned-with-the-subscription-response-path-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getMessage()).contains("source failed");
        });
    }

    @Test
    public void perEventExtensionsAreIncludedInTheEmittedResult() {
        DataFetcherResult<Object> event = DataFetcherResult.newResult()
                .data(Map.of("sender", "Ada", "text", "body"))
                .extensions(Map.of("sequence", 1)).build();
        GraphQL graphQL = subscriptionGraphQL("message", environment -> publisher(List.of(event)));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("per-event-extensions-are-included-in-the-emitted-result-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> publisher = result.getData();
        assertThat(publisher).isNotNull();
        List<ExecutionResult> events = CollectingSubscriber.collect(publisher);

        assertThat(events).singleElement().satisfies(delivery -> {
            assertSuccessfulData(delivery, Map.of("message", Map.of("sender", "Ada")));
            assertThat(delivery.getExtensions()).containsEntry("sequence", 1).hasSize(1);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("subscriptionVariants")
    public void subscriptionSupportsBothPublisherInterfaces(String scenario, boolean flow, int size,
                                                             String field, boolean repeatSubscription) {
        List<Map<String, String>> messages = messages(size);
        Flow.Publisher<Object> flowPublisher = publisher(messages);
        Object publisher = flow ? flowPublisher : FlowAdapters.toPublisher(flowPublisher);
        AtomicReference<Integer> roomId = new AtomicReference<>();
        GraphQL graphQL = subscriptionGraphQL("message", environment -> {
            roomId.set(environment.getArgument("roomId"));
            return publisher;
        });
        String selection = field.equals("message") ? "message" : field + ": message";
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("subscription-supports-both-publisher-interfaces-query") + selection + DOCUMENTS.text("subscription-supports-both-publisher-interfaces-query-2") + MESSAGE_FIELDS + DOCUMENTS.text("subscription-supports-both-publisher-interfaces-query-3")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(roomId).hasValue(123);
        Publisher<ExecutionResult> events = result.getData();
        assertThat(events).isInstanceOf(SubscriptionPublisher.class);
        List<Map<String, Map<String, String>>> expected = messages.stream().map(message -> Map.of(field, message)).toList();
        assertThat(eventData(CollectingSubscriber.collect(events))).containsExactlyElementsOf(expected);
        if (repeatSubscription) {
            assertThat(eventData(CollectingSubscriber.collect(events))).containsExactlyElementsOf(expected);
        }
    }

    @Test
    public void subscriptionRejectsASourceThatDoesNotReturnAPublisher() {
        GraphQL graphQL = subscriptionGraphQL("message", environment -> "Not a Publisher");
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("per-event-extensions-are-included-in-the-emitted-result-query")).build();
        Throwable failure = null;

        try {
            graphQL.execute(input);
        } catch (AssertException expected) {
            failure = expected;
        }

        assertThat(failure).isInstanceOf(AssertException.class).hasMessageContaining("must return a Publisher of events");
    }

    @Test
    public void subscriptionDeliversEarlierEventsBeforeAnUpstreamFailure() {
        RuntimeException boom = new IllegalStateException("Bang!");
        List<Map<String, String>> messages = messages(5);
        Flow.Publisher<Object> source = subscriber -> {
            try (SubmissionPublisher<Object> publisher = new SubmissionPublisher<>(Runnable::run, messages.size())) {
                publisher.subscribe(subscriber);
                messages.forEach(publisher::submit);
                publisher.closeExceptionally(boom);
            }
        };
        GraphQL graphQL = subscriptionGraphQL("message", environment -> FlowAdapters.toPublisher(source));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> observer = new OperationEventSubscriber<>(Long.MAX_VALUE);
        events.subscribe(observer);
        assertThat(observer.awaitTermination()).isSameAs(boom);
        assertThat(eventData(observer.getValues()))
                .containsExactlyElementsOf(messages.stream().map(message -> Map.of("message", message)).toList());
    }

    @Test
    public void aNonNullViolationAffectsOnlyItsSubscriptionEvent() {
        List<Map<String, String>> expected = messages(10);
        List<Map<String, String>> sourceEvents = new ArrayList<>(expected);
        sourceEvents.set(5, Map.of());
        GraphQL graphQL = subscriptionGraphQL("message", environment -> publisher(sourceEvents));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        List<ExecutionResult> events = CollectingSubscriber.collect(result.getData());
        assertThat(events).hasSize(10);
        ExecutionResult invalid = events.get(5);
        assertThat(invalid.<Object>getData()).isEqualTo(singletonMap("message", null));
        assertThat(invalid.getErrors()).hasOnlyElementsOfType(NonNullableFieldWasNullError.class)
                .extracting(GraphQLError::getPath).containsExactly(List.of("message", "sender"), List.of("message", "text"));
        assertThat(eventData(events.subList(0, 5)))
                .containsExactlyElementsOf(expected.subList(0, 5).stream().map(message -> Map.of("message", message)).toList());
        assertThat(eventData(events.subList(6, 10)))
                .containsExactlyElementsOf(expected.subList(6, 10).stream().map(message -> Map.of("message", message)).toList());
    }

    @Test
    public void subscriptionKeepsErrorsAtTheSourceEventAndFieldWhereTheyOccurred() {
        List<Map<String, String>> messages = messages(10);
        List<DataFetcherResult<Object>> sourceEvents = IntStream.range(0, messages.size())
                .mapToObj(index -> messageEvent(messages.get(index), index)).toList();
        DataFetcher<?> source = environment -> DataFetcherResult.newResult().data(publisher(sourceEvents))
                .error(GraphqlErrorBuilder.newError().message("source warning").build()).build();
        DataFetcher<?> sender = environment -> {
            String value = environment.<Map<String, String>>getSource().get("sender");
            if (!"sender1".equals(value)) {
                return value;
            }
            return DataFetcherResult.newResult().data(value).error(GraphqlErrorBuilder.newError().message("field warning").build()).build();
        };
        GraphQL graphQL = subscriptionGraphQL(source, sender);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("source warning");
        List<ExecutionResult> events = CollectingSubscriber.collect(result.getData());
        assertThat(events).hasSize(10).extracting(event -> event.<Object>getData())
                .containsExactlyElementsOf(messages.stream().map(message -> Map.of("message", message)).toList());
        assertThat(events.get(1).getErrors()).extracting(GraphQLError::getMessage).containsExactly("event warning", "field warning");
        assertThat(events.subList(2, 10)).allSatisfy(event -> assertThat(event.getErrors()).isEmpty());
        assertThat(events.get(0).getErrors()).isEmpty();
    }

    @Test
    public void localContextFromEachSubscriptionEventReachesItsChildFetcher() {
        List<Map<String, String>> messages = messages(10);
        List<DataFetcherResult<Object>> sourceEvents = IntStream.range(0, messages.size())
                .mapToObj(index -> DataFetcherResult.newResult().data((Object) messages.get(index)).localContext(index).build())
                .toList();
        DataFetcher<?> source = environment -> DataFetcherResult.newResult().data(publisher(sourceEvents)).build();
        DataFetcher<?> sender = environment ->
                environment.<Map<String, String>>getSource().get("sender") + "-lc:" + environment.getLocalContext();
        GraphQL graphQL = subscriptionGraphQL(source, sender);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        List<ExecutionResult> events = CollectingSubscriber.collect(result.getData());
        List<Map<String, Map<String, String>>> expected = IntStream.range(0, messages.size())
                .mapToObj(index -> Map.of("message", Map.of("sender", "sender" + index + "-lc:" + index, "text", "text" + index)))
                .toList();
        assertThat(eventData(events)).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {true, false})
    public void subscriptionDeliveryCanFollowSourceOrderOrCompletionOrder(boolean keepSourceOrder) {
        List<Map<String, String>> messages = messages(10);
        List<Runnable> completions = new ArrayList<>();
        DataFetcher<?> source = environment -> publisher(messages);
        DataFetcher<?> sender = environment -> {
            String value = environment.<Map<String, String>>getSource().get("sender");
            CompletableFuture<String> future = new CompletableFuture<>();
            completions.add(() -> future.complete(value));
            return future;
        };
        GraphQL graphQL = subscriptionGraphQL(source, sender);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, keepSourceOrder)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> observer = new OperationEventSubscriber<>(Long.MAX_VALUE);
        events.subscribe(observer);
        assertThat(completions).hasSize(10);
        assertThat(observer.getValues()).isEmpty();
        for (int index = completions.size() - 1; index >= 0; index--) {
            completions.get(index).run();
        }

        assertThat(observer.awaitTermination()).isNull();
        List<Map<String, Map<String, String>>> expected = IntStream.range(0, messages.size())
                .mapToObj(index -> Map.of("message", messages.get(keepSourceOrder ? index : messages.size() - index - 1)))
                .toList();
        assertThat(eventData(observer.getValues())).containsExactlyElementsOf(expected);
    }

    @Test
    public void subscriptionInstrumentsInitialResultAndEveryEmittedEvent() {
        List<Map<String, String>> messages = messages(10);
        InstrumentedSubscription instrumentation = new InstrumentedSubscription();
        GraphQL graphQL = subscriptionGraphQL("message", environment -> publisher(messages))
                .transform(builder -> builder.instrumentation(instrumentation));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(instrumentation.getInstrumentedResults()).isEqualTo(1);
        assertThat(instrumentation.getFieldEvents()).isEmpty();
        List<ExecutionResult> deliveries = CollectingSubscriber.collect(result.getData());

        assertThat(eventData(deliveries)).containsExactlyElementsOf(
                messages.stream().map(message -> Map.of("message", message)).toList());
        assertThat(instrumentation.getInstrumentedResults()).isEqualTo(11);
        assertThat(instrumentation.getFieldEvents()).containsExactlyElementsOf(IntStream.range(0, 10)
                .mapToObj(index -> List.of("begin message", "complete message")).flatMap(List::stream).toList());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {true, false})
    public void reactiveInstrumentationFinishesWithTheSubscriptionStream(boolean sourceFails) {
        List<Map<String, String>> messages = messages(2);
        RuntimeException failure = new IllegalStateException("upstream error");
        InstrumentedSubscription instrumentation = new InstrumentedSubscription();
        GraphQL graphQL = subscriptionGraphQL("message", environment ->
                sourceFails ? failingPublisher(messages, failure) : publisher(messages))
                .transform(builder -> builder.instrumentation(instrumentation));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(instrumentation.getStreamTypes()).containsExactly(InstrumentationReactiveResultsParameters.ResultType.SUBSCRIPTION);
        assertThat(instrumentation.getCompletedStreams()).isZero();
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> subscriber = new OperationEventSubscriber<>(Long.MAX_VALUE);
        events.subscribe(subscriber);

        assertThat(subscriber.awaitTermination()).isEqualTo(sourceFails ? failure : null);
        assertThat(eventData(subscriber.getValues())).containsExactlyElementsOf(
                messages.stream().map(message -> Map.of("message", message)).toList());
        assertThat(instrumentation.getCompletedStreams()).isEqualTo(1);
        assertThat(instrumentation.getStreamFailures()).isEqualTo(sourceFails ? List.of(failure) : List.of());
    }

    @Test
    public void cancellingASubscriptionCancelsItsSourceAndReportsAnError() {
        AtomicInteger emitted = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        List<Map<String, String>> values = messages(10);
        Flow.Publisher<Map<String, String>> source = subscriber ->
                subscriber.onSubscribe(new CountingFlowSubscription<>(subscriber, values, emitted, cancellations));
        CompletableFuture<String> senderValue = new CompletableFuture<>();
        GraphQL graphQL = subscriptionGraphQL(environment -> source, environment -> senderValue);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, true)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> subscriber = new OperationEventSubscriber<>(1);
        events.subscribe(subscriber);
        assertThat(emitted).hasValue(1);
        assertThat(subscriber.getValues()).isEmpty();
        input.cancel();
        senderValue.complete("sender0");
        subscriber.requestMore(1);

        subscriber.awaitTermination();
        assertThat(subscriber.getValues()).singleElement().satisfies(event ->
                assertThat(event.getErrors()).first().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getException()).isInstanceOf(AbortExecutionException.class);
                    assertThat(error.getMessage()).contains("Execution has been asked to be cancelled");
                }));
        assertThat(cancellations).hasValue(1);
        assertThat(emitted).hasValue(2);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void eachSubscriptionEventGetsAnIndependentDataLoaderBatch(boolean exhausted) throws ReflectiveOperationException {
        List<List<String>> batches = new ArrayList<>();
        DataLoader<String, String> names = DataLoaderFactory.newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(List.of("Luna", "Skipper"));
        });
        DataLoaderRegistry registry = new DataLoaderRegistry().register("names", names);
        InstrumentedSubscription instrumentation = new InstrumentedSubscription();
        List<List<String>> keys = IntStream.range(0, 3)
                .mapToObj(index -> List.of("Luna" + index, "Skipper" + index)).toList();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Subscription", type -> type.dataFetcher("newDogs", environment -> publisher(keys)))
                .type("Dog", type -> type.dataFetcher("name", environment ->
                        environment.<String, String>getDataLoader("names").load(environment.getSource())))
                .build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("each-subscription-event-gets-an-independent-data-loader-batch-schema"), wiring).instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("each-subscription-event-gets-an-independent-data-loader-batch-query"))
                .dataLoaderRegistry(registry).build();
        GraphQL.unusualConfiguration(input).dataloaderConfig().enableDataLoaderExhaustedDispatching(exhausted);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        List<ExecutionResult> deliveries = CollectingSubscriber.collect(result.getData());
        Object expected = Map.of("newDogs", List.of(Map.of("name", "Luna"), Map.of("name", "Skipper")));
        assertThat(eventData(deliveries)).containsExactly(expected, expected, expected);
        assertThat(batches).containsExactlyElementsOf(keys);
        assertNoSubscriptionDispatchState(instrumentation.getExecutionContext().getDataLoaderDispatcherStrategy());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamMappingFailures")
    public void subscriptionStopsWhenAnEventMappingFails(String scenario, boolean ordered, boolean asynchronous) {
        RuntimeException failure = new IllegalStateException("Bang");
        List<Map<String, String>> messages = messages(10);
        AtomicInteger emitted = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        Flow.Publisher<Map<String, String>> source =
                subscriber -> subscriber.onSubscribe(new CountingFlowSubscription<>(subscriber, messages, emitted, cancellations));
        GraphQL graphQL = subscriptionGraphQL("message", environment -> source)
                .transform(builder -> builder.instrumentation(new SubscriptionMappingFailure(asynchronous, failure)));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, ordered)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> subscriber = new OperationEventSubscriber<>(Long.MAX_VALUE);
        events.subscribe(subscriber);

        Throwable failureSeen = subscriber.awaitTermination();
        assertThat(failureSeen).satisfiesAnyOf(
                error -> assertThat(error).isSameAs(failure),
                error -> assertThat(error).hasRootCause(failure));
        assertThat(eventData(subscriber.getValues())).containsExactlyElementsOf(
                messages.subList(0, 5).stream().map(message -> Map.of("message", message)).toList());
        assertThat(emitted).hasValue(6);
        assertThat(cancellations).hasValue(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void upstreamFailureTerminatesWithoutWaitingForPendingSubscriptionEvents(boolean ordered) {
        RuntimeException failure = new IllegalStateException("upstream failure");
        CompletableFuture<String> sender = new CompletableFuture<>();
        List<Map<String, String>> messages = messages(1);
        GraphQL graphQL = subscriptionGraphQL(environment -> failingPublisher(messages, failure), environment -> sender);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("subscription-delivers-earlier-events-before-an-upstream-failure-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, ordered)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Publisher<ExecutionResult> events = result.getData();
        OperationEventSubscriber<ExecutionResult> subscriber = new OperationEventSubscriber<>(Long.MAX_VALUE);
        events.subscribe(subscriber);

        assertThat(subscriber.awaitTermination()).isSameAs(failure);
        assertThat(sender).isNotDone();
        sender.complete("late");
        assertThat(subscriber.getValues()).isEmpty();
    }

    // Reactive query fetchers

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void queryFieldAcceptsAnImmediatePublisherValue(boolean flow) {
        AtomicInteger emitted = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        Flow.Publisher<String> source = subscriber ->
                subscriber.onSubscribe(new CountingFlowSubscription<>(subscriber, List.of("X"), emitted, cancellations));
        GraphQL graphQL = reactiveQueryGraphQL(environment -> publisherInterface(source, flow));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-field-accepts-an-immediate-publisher-value-query")).build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isDone();
        assertSuccessfulData(pending.orTimeout(5, TimeUnit.SECONDS).join(), Map.of("value", "X"));
        assertThat(emitted).hasValue(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void queryRemainsPendingUntilItsPublisherEmits(boolean flow) {
        try (SubmissionPublisher<String> source = new SubmissionPublisher<>(Runnable::run, 1)) {
            GraphQL graphQL = reactiveQueryGraphQL(environment -> publisherInterface(source, flow));
            ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-field-accepts-an-immediate-publisher-value-query")).build();

            CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

            assertThat(pending).isNotDone();
            assertThat(source.getNumberOfSubscribers()).isEqualTo(1);
            source.submit("X");
            assertSuccessfulData(pending.orTimeout(5, TimeUnit.SECONDS).join(), Map.of("value", "X"));
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void queryPublisherFailureAppearsAtTheFieldResponsePath(boolean flow) {
        RuntimeException failure = new IllegalStateException("Bang!");
        Flow.Publisher<Object> source = failingPublisher(List.of(), failure);
        GraphQL graphQL = reactiveQueryGraphQL(environment -> publisherInterface(source, flow));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-publisher-failure-appears-at-the-field-response-path-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("alias", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getException()).isSameAs(failure);
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void queryPublisherWithoutAnItemResolvesToNull(boolean flow) {
        Flow.Publisher<Object> source = publisher(List.of());
        GraphQL graphQL = reactiveQueryGraphQL(environment -> publisherInterface(source, flow));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-field-accepts-an-immediate-publisher-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, singletonMap("value", null));
    }

    @Test
    public void queryTakesOnlyTheFirstPublisherValue() {
        AtomicInteger emitted = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        Flow.Publisher<String> source = subscriber ->
                subscriber.onSubscribe(new CountingFlowSubscription<>(subscriber, List.of("X", "Y", "Z"), emitted, cancellations));
        Publisher<String> reactiveSource = FlowAdapters.toPublisher(source);
        GraphQL graphQL = reactiveQueryGraphQL(environment -> reactiveSource);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-field-accepts-an-immediate-publisher-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("value", "X"));
        assertThat(emitted).hasValue(1);
        assertThat(cancellations).hasValue(1);
        assertThat(CollectingSubscriber.collect(reactiveSource)).containsExactly("X", "Y", "Z");
        assertThat(emitted).hasValue(4);
    }

    @Test
    public void queryCompletesMixedPublisherFutureAndMaterializedFetchers() {
        try (SubmissionPublisher<String> reactiveSource = new SubmissionPublisher<>(Runnable::run, 1);
             SubmissionPublisher<String> flowSource = new SubmissionPublisher<>(Runnable::run, 1)) {
            RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                    .dataFetcher("reactive", environment -> FlowAdapters.toPublisher(reactiveSource))
                    .dataFetcher("flow", environment -> flowSource)
                    .dataFetcher("future", environment -> CompletableFuture.completedFuture("future"))
                    .dataFetcher("direct", environment -> "direct")).build();
            GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("query-completes-mixed-publisher-future-and-materialized-fetchers-schema"), wiring);
            ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-completes-mixed-publisher-future-and-materialized-fetchers-query")).build();

            CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

            assertThat(pending).isNotDone();
            flowSource.submit("flow");
            assertThat(pending).isNotDone();
            reactiveSource.submit("reactive");
            assertSuccessfulData(pending.orTimeout(5, TimeUnit.SECONDS).join(),
                    Map.of("reactive", "reactive", "flow", "flow", "future", "future", "direct", "direct"));
        }
    }

    // Incremental delivery

    @Test
    public void emitsInitialDataAndThenAnAliasedDeferredPatch() {
        AtomicInteger deferredCalls = new AtomicInteger();
        GraphQL graphQL = incrementalGraphQL(deferredCalls);
        ExecutionInput input = deferredRequest(true, true);

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        IncrementalExecutionResult incremental = (IncrementalExecutionResult) result;
        assertThat(incremental.toSpecification())
                .isEqualTo(Map.of("data", Map.of("article", Map.of("identifier", "1")), "hasNext", true));
        assertThat(deferredCalls.get()).isEqualTo(0);

        List<DelayedIncrementalPartialResult> patches = CollectingSubscriber.collect(incremental.getIncrementalItemPublisher());

        assertThat(patches).singleElement().extracting(DelayedIncrementalPartialResult::toSpecification)
                .isEqualTo(Map.of(
                        "hasNext", false,
                        "incremental", List.of(Map.of("label", "summary", "path", List.of("article"),
                                "data", Map.of("preview", "short summary")))));
        assertThat(deferredCalls.get()).isEqualTo(1);
    }

    @ParameterizedTest(name = "[{index}] incremental support={0}")
    @ValueSource(booleans = {true, false})
    public void disabledDeferReturnsTheFieldInTheInitialResponse(boolean featureEnabled) {
        AtomicInteger deferredCalls = new AtomicInteger();
        GraphQL graphQL = incrementalGraphQL(deferredCalls);
        ExecutionInput input = deferredRequest(featureEnabled, !featureEnabled);

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isNotInstanceOf(IncrementalExecutionResult.class);
        assertSuccessfulData(result, Map.of("article", Map.of("identifier", "1", "preview", "short summary")));
        assertThat(deferredCalls.get()).isEqualTo(1);
    }

    @Test
    public void deferredFetchFailureIsReportedInThePatchWithItsResponsePath() {
        GraphQL graphQL = incrementalGraphQL(new AtomicInteger());
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("deferred-fetch-failure-is-reported-in-the-patch-with-its-response-path-query"));
        GraphQL.unusualConfiguration(builder).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = builder.build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        IncrementalExecutionResult initial = (IncrementalExecutionResult) result;
        assertSuccessfulData(initial, Map.of("article", Map.of("id", "1")));

        List<DelayedIncrementalPartialResult> patches = CollectingSubscriber.collect(initial.getIncrementalItemPublisher());

        assertThat(patches).singleElement().extracting(DelayedIncrementalPartialResult::hasNext).isEqualTo(false);
        assertThat(patches).flatExtracting(DelayedIncrementalPartialResult::getIncremental).singleElement()
                .isInstanceOfSatisfying(DeferPayload.class, DeliveryContractTest::assertDeferredFailure);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deferredPostOperations")
    public void deliversDeferredPostSelections(String scenario, String query, Map<String, Object> initialData,
                                                List<Map<String, Object>> patches) {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(query, Map.of(), true);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, initialData);
        assertThat(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher()))
                .extracting(DelayedIncrementalPartialResult::toSpecification).containsExactlyElementsOf(patches);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deferConditions")
    public void deferConditionControlsWhetherAPatchIsPublished(String scenario, String query,
                                                                 Map<String, Object> variables, boolean enabled,
                                                                 boolean emitsPatch) {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(query, variables, enabled);

        ExecutionResult result = graphQL.execute(input);

        if (emitsPatch) {
            IncrementalExecutionResult incremental = assertInitialPatchResult(result, POST_ID_DATA);
            assertThat(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher()))
                    .extracting(DelayedIncrementalPartialResult::toSpecification)
                    .containsExactly(frame(false, patch(POST_PATH, Map.of("summary", SUMMARY))));
            return;
        }
        assertThat(result).isNotInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification()).isEqualTo(Map.of("data",
                Map.of("post", Map.of("id", "1001", "summary", SUMMARY))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("independentDeferredOperations")
    public void independentPatchesFollowCompletionOrder(String scenario, String query, Map<String, Object> initialData,
                                                         List<Map<String, Object>> patches) {
        CompletableFuture<String> text = new CompletableFuture<>();
        GraphQL graphQL = deferredPostGraphQL(text);
        ExecutionInput input = deferPostRequest(query, Map.of(), true);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, initialData);
        CollectingSubscriber<DelayedIncrementalPartialResult> subscriber = new CollectingSubscriber<>();
        incremental.getIncrementalItemPublisher().subscribe(subscriber);
        text.complete(TEXT);

        assertThat(subscriber.awaitItems()).extracting(DelayedIncrementalPartialResult::toSpecification)
                .containsExactlyElementsOf(patches);
    }

    @Test
    public void nestedPatchFollowsTheAliasedParentThatUsesADifferentArgument() {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("nested-patch-follows-the-aliased-parent-that-uses-a-different-argument-query"), Map.of(), true);
        Map<String, Object> secondPost = patch(List.of(), Map.of("post2", Map.of("id2", "2")));
        Map<String, Object> thirdPost = labeledPatch(List.of(), "defer-post3", Map.of("post3", Map.of()));
        Map<String, Object> thirdId = labeledPatch(List.of("post3"), "defer-id3", Map.of("id3", "3"));

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, Map.of("postById", Map.of("id", "1")));
        List<Map<String, Object>> payloads = patchSpecifications(incremental, 3);
        assertThat(payloads).containsExactlyInAnyOrder(secondPost, thirdPost, thirdId);
        assertThat(payloads.indexOf(thirdId)).isGreaterThan(payloads.indexOf(thirdPost));
    }

    @Test
    public void duplicateDeferredSelectionsDeliverTheirOwnLabels() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT), environment -> {
            fetches.incrementAndGet();
            return SUMMARY;
        }, CompletableFuture.completedFuture("world"));
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("duplicate-deferred-selections-deliver-their-own-labels-query"), Map.of(), true);
        Map<String, Object> summary = Map.of("summary", SUMMARY);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, Map.of("post", Map.of()));
        assertThat(patchSpecifications(incremental, 3)).containsExactlyInAnyOrder(
                patch(POST_PATH, summary), labeledPatch(POST_PATH, "defer-inner", summary),
                labeledPatch(POST_PATH, "defer-outer", summary));
        assertThat(fetches).hasValue(1);
    }

    @Test
    public void listItemPatchesUseTheirResponseIndex() {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("list-item-patches-use-their-response-index-query"), Map.of(), true);
        Map<String, Object> initial = Map.of("posts", List.of(POST_ID, Map.of("id", "1002"), Map.of("id", "1003")));
        Map<String, Object> wordCount = Map.of("wordCount", 45999);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, initial);
        assertThat(patchSpecifications(incremental, 3)).containsExactlyInAnyOrder(
                patch(List.of("posts", 0), wordCount), patch(List.of("posts", 1), wordCount),
                patch(List.of("posts", 2), wordCount));
    }

    @Test
    public void nonDeferredFragmentWinsWhenBothFragmentsSelectTheSameField() {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("non-deferred-fragment-wins-when-both-fragments-select-the-same-field-query"), Map.of(), true);

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isNotInstanceOf(IncrementalExecutionResult.class);
        assertSuccessfulData(result, Map.of("post", Map.of("text", TEXT, "summary", SUMMARY)));
    }

    @Test
    public void nonNullFailureInTheInitialPayloadDoesNotHideTheScheduledPatch() {
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("non-null-failure-in-the-initial-payload-does-not-hide-the-scheduled-patch-query"), Map.of(), true);
        Map<String, Object> error = deferError(NULL_ERROR_MESSAGE,
                List.of("post", "nonNullableError"), "NullValueInNonNullableField");

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification())
                .isEqualTo(Map.of("data", nullField("post"), "errors", List.of(error), "hasNext", true));
        IncrementalExecutionResult incremental = (IncrementalExecutionResult) result;
        assertThat(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher()))
                .extracting(DelayedIncrementalPartialResult::toSpecification)
                .containsExactly(frame(false, patch(POST_PATH, Map.of("summary", SUMMARY))));
    }

    @Test
    public void deferredSiblingsShareOneDataLoaderBatch() {
        AtomicReference<List<String>> keys = new AtomicReference<>();
        AtomicInteger batches = new AtomicInteger();
        DataLoaderRegistry registry = new DataLoaderRegistry();
        registry.register("deferred", DataLoaderFactory.<String, String>newDataLoader(batch -> {
            batches.incrementAndGet();
            keys.set(List.copyOf(batch));
            return CompletableFuture.completedFuture(batch);
        }));
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT));
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("deferred-siblings-share-one-data-loader-batch-query")).dataLoaderRegistry(registry);
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, POST_ID_DATA);
        assertThat(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher()))
                .extracting(DelayedIncrementalPartialResult::toSpecification)
                .containsExactly(frame(false, patch(POST_PATH,
                        Map.of("fieldWithDataLoader1", "1001-fieldWithDataLoader1",
                                "fieldWithDataLoader2", "1001-fieldWithDataLoader2"))));
        assertThat(batches).hasValue(1);
        assertThat(keys.get()).containsExactlyInAnyOrder("1001-fieldWithDataLoader1", "1001-fieldWithDataLoader2");
    }

    @ParameterizedTest(name = "[{index}] eager={0}")
    @ValueSource(booleans = {true, false})
    public void eagerIncrementalConfigurationControlsWhenTheDeferredFetcherStarts(boolean eager) {
        CompletableFuture<String> hello = new CompletableFuture<>();
        CompletableFuture<String> summary = new CompletableFuture<>();
        AtomicInteger deferredStarts = new AtomicInteger();
        GraphQL graphQL = deferredPostGraphQL(CompletableFuture.completedFuture(TEXT), environment -> {
            deferredStarts.incrementAndGet();
            return summary;
        }, hello);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("eager-incremental-configuration-controls-when-the-deferred-fetcher-starts-query"));
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true)
                .enableEarlyIncrementalFieldExecution(eager);
        ExecutionInput input = request.build();

        CompletableFuture<ExecutionResult> result = graphQL.executeAsync(input);

        assertThat(result.isDone()).isFalse();
        assertThat(deferredStarts).hasValue(eager ? 1 : 0);
        hello.complete("world");
        ExecutionResult initial = result.orTimeout(5, TimeUnit.SECONDS).join();
        IncrementalExecutionResult incremental = assertInitialPatchResult(initial, Map.of("hello", "world"));
        assertThat(deferredStarts).hasValue(eager ? 1 : 0);

        CollectingSubscriber<DelayedIncrementalPartialResult> subscriber = new CollectingSubscriber<>();
        incremental.getIncrementalItemPublisher().subscribe(subscriber);
        assertThat(deferredStarts).hasValue(1);
        summary.complete(SUMMARY);

        assertThat(subscriber.awaitItems()).extracting(DelayedIncrementalPartialResult::toSpecification)
                .containsExactly(frame(false, patch(List.of(), Map.of("post", Map.of("summary", SUMMARY)))));
    }

    @Test
    public void siblingDeferredBranchesEnqueueChildrenAsTheirParentsFinish() {
        Map<String, CompletableFuture<Map<String, String>>> roots = Map.of(
                "A", new CompletableFuture<>(), "B", new CompletableFuture<>(), "C", new CompletableFuture<>());
        Map<String, CompletableFuture<String>> children = Map.of(
                "A", new CompletableFuture<>(), "B", new CompletableFuture<>(), "C", new CompletableFuture<>());
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("node", environment ->
                        roots.get(environment.<String>getArgument("id"))))
                .type("Node", node -> node.dataFetcher("value", environment -> {
                    Map<String, String> source = environment.getSource();
                    return children.get(source.get("id"));
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("sibling-deferred-branches-enqueue-children-as-their-parents-finish-schema"),
                wiring);
        ExecutionInput input = deferPostRequest(DOCUMENTS.text("sibling-deferred-branches-enqueue-children-as-their-parents-finish-query"), Map.of(), true);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertInitialPatchResult(result, Map.of());
        CollectingSubscriber<DelayedIncrementalPartialResult> subscriber = new CollectingSubscriber<>();
        incremental.getIncrementalItemPublisher().subscribe(subscriber);
        roots.get("C").complete(Map.of("id", "C"));
        children.get("C").complete("C_Child");
        roots.get("B").complete(Map.of("id", "B"));
        roots.get("A").complete(Map.of("id", "A"));
        children.get("B").complete("B_Child");
        children.get("A").complete("A_Child");

        assertThat(subscriber.awaitItems()).extracting(DelayedIncrementalPartialResult::toSpecification).containsExactly(
                frame(true, patch(List.of(), Map.of("c", Map.of("id", "C")))),
                frame(true, patch(List.of("c"), Map.of("value", "C_Child"))),
                frame(true, patch(List.of(), Map.of("b", Map.of("id", "B")))),
                frame(true, patch(List.of(), Map.of("a", Map.of("id", "A")))),
                frame(true, patch(List.of("b"), Map.of("value", "B_Child"))),
                frame(false, patch(List.of("a"), Map.of("value", "A_Child"))));
    }

    private static Stream<Arguments> deferredPostOperations() {
        Map<String, Object> summaryPatch = patch(POST_PATH, Map.of("summary", SUMMARY));
        Map<String, Object> postSummaryAndText = patch(POST_PATH, Map.of("summary", SUMMARY, "text", TEXT));
        return Stream.of(
                Arguments.of("unnamed inline fragment", DOCUMENTS.text("deferred-post-operations-query"),
                        POST_ID_DATA, List.of(frame(false, summaryPatch))),
                Arguments.of("aliased parent and fields",
                        DOCUMENTS.text("deferred-post-operations-query-2"),
                        Map.of("postAlias", Map.of("idAlias", "1001")),
                        List.of(frame(false, patch(List.of("postAlias"), Map.of("summaryAlias", SUMMARY))))),
                Arguments.of("labeled patch", DOCUMENTS.text("deferred-post-operations-query-3"),
                        POST_ID_DATA, List.of(frame(false, labeledPatch(POST_PATH, "summary-defer", Map.of("summary", SUMMARY))))),
                Arguments.of("explicit null label", DOCUMENTS.text("deferred-post-operations-query-4"),
                        POST_ID_DATA, List.of(frame(false, summaryPatch))),
                Arguments.of("nullable field", DOCUMENTS.text("deferred-post-operations-query-5"),
                        POST_ID_DATA, List.of(frame(false, patch(POST_PATH, nullField("resolvesToNull"))))),
                Arguments.of("named fragment", DOCUMENTS.text("deferred-post-operations-query-6"),
                        POST_ID_DATA, List.of(frame(false, postSummaryAndText))),
                Arguments.of("two fields in one patch", DOCUMENTS.text("deferred-post-operations-query-7"),
                        POST_ID_DATA, List.of(frame(false, postSummaryAndText))),
                Arguments.of("empty initial object", DOCUMENTS.text("deferred-post-operations-query-8"),
                        Map.of("post", Map.of()), List.of(frame(false, summaryPatch))),
                Arguments.of("deferred root field", DOCUMENTS.text("deferred-post-operations-query-9"),
                        Map.of("hello", "world"), List.of(frame(false, patch(List.of(), POST_ID_DATA)))),
                Arguments.of("three nested levels", DOCUMENTS.text("deferred-post-operations-query-10"), Map.of(), List.of(
                        frame(true, patch(List.of(), POST_ID_DATA)),
                        frame(true, patch(POST_PATH, Map.of("summary", SUMMARY, "latestComment", Map.of("title", "Comment title")))),
                        frame(false, patch(List.of("post", "latestComment"), Map.of("content", "Full content"))))),
                Arguments.of("deferred and immediate fragments on the same type", DOCUMENTS.text("deferred-post-operations-query-11"), Map.of("post", Map.of("id", "1001", "text", TEXT)), List.of(frame(false, summaryPatch))),
                Arguments.of("Post implements the deferred interface", itemDeferQuery("Post"),
                        Map.of("item", Map.of("__typename", "Post", "id", "1001", "text", TEXT)),
                        List.of(frame(false, patch(List.of("item"), Map.of("summary", SUMMARY))))),
                Arguments.of("nested data and error in root patch", DOCUMENTS.text("deferred-post-operations-query-12"),
                        Map.of("hello", "world"), List.of(frame(false, failedPatch(List.of(),
                                Map.of("post", Map.of("dataAndError", "data")), dataAndErrorSpecification())))));
    }

    private static Stream<Arguments> deferConditions() {
        String variableQuery = DOCUMENTS.text("defer-conditions-query");
        return Stream.of(
                Arguments.of("incremental support disabled", DOCUMENTS.text("deferred-post-operations-query"), Map.of(), false, false),
                Arguments.of("true literal", DOCUMENTS.text("defer-conditions-query-2"), Map.of(), true, true),
                Arguments.of("false literal", DOCUMENTS.text("defer-conditions-query-3"), Map.of(), true, false),
                Arguments.of("true variable", variableQuery, Map.of("condition", true), true, true),
                Arguments.of("false variable", variableQuery, Map.of("condition", false), true, false));
    }

    private static Stream<Arguments> independentDeferredOperations() {
        Map<String, Object> summaryPatch = patch(POST_PATH, Map.of("summary", SUMMARY));
        Map<String, Object> textPatch = patch(POST_PATH, Map.of("text", TEXT));
        Map<String, Object> aliasedIds = Map.of("firstId", "1001", "secondId", "1001", "thirdId", "1001");
        List<String> mutationPath = List.of("addPost");
        List<String> itemPath = List.of("item");
        return Stream.concat(Stream.of(
                Arguments.of("independent labels", DOCUMENTS.text("independent-deferred-operations-query"), POST_ID_DATA, List.of(
                        frame(true, labeledPatch(POST_PATH, "summary-defer", Map.of("summary", SUMMARY))),
                        frame(false, labeledPatch(POST_PATH, "text-defer", Map.of("text", TEXT))))),
                Arguments.of("later fragment finishes first", DOCUMENTS.text("independent-deferred-operations-query-2"),
                        POST_ID_DATA, List.of(frame(true, summaryPatch), frame(false, textPatch))),
                Arguments.of("preserved aliases between fragments", DOCUMENTS.text("independent-deferred-operations-query-3"), Map.of("post", aliasedIds), List.of(frame(true, summaryPatch), frame(false, textPatch))),
                Arguments.of("mutation with two patches", DOCUMENTS.text("independent-deferred-operations-query-4"), Map.of("addPost", aliasedIds), List.of(
                        frame(true, patch(mutationPath, Map.of("summary", SUMMARY))),
                        frame(false, patch(mutationPath, Map.of("text", TEXT))))),
                Arguments.of("Page implements the deferred interface", itemDeferQuery("Page"),
                        Map.of("item", Map.of("__typename", "Page", "id", "1001")), List.of(
                        frame(true, patch(itemPath, Map.of("summary", "A page summary"))),
                        frame(false, patch(itemPath, Map.of("text", "The page full text")))))),
                deferredErrors(textPatch));
    }

    private static Stream<Arguments> deferredErrors(Map<String, Object> textPatch) {
        Map<String, Object> fetcherError = new LinkedHashMap<>(deferError(
                "Exception while fetching data (/post/dataFetcherError) : Bang!!!",
                List.of("post", "dataFetcherError"), "DataFetchingException"));
        fetcherError.put("locations", List.of(Map.of("line", 5, "column", 7)));
        return Stream.of(
                errorThenText("fetcher exception", DOCUMENTS.text("deferred-errors-query"), failedPatch(POST_PATH, nullField("dataFetcherError"), fetcherError), textPatch),
                errorThenText("data alongside field error", DOCUMENTS.text("deferred-errors-query-2"),
                        failedPatch(POST_PATH, Map.of("dataAndError", "data"), dataAndErrorSpecification()), textPatch),
                errorThenText("unresolved abstract type", DOCUMENTS.text("deferred-errors-query-3"), failedPatch(List.of(), nullField("item"), deferError(
                        "Can't resolve '/item'. Abstract type 'Item' must resolve to an Object type at runtime for field "
                                + "'Query.item'. Could not determine the exact type of 'Item'",
                        List.of("item"), "DataFetchingException")), textPatch),
                errorThenText("serialization failure", DOCUMENTS.text("deferred-errors-query-4"),
                        failedPatch(POST_PATH, nullField("coercionError"), deferError(
                                "Can't serialize value (/post/coercionError) : Expected a value that can be converted to type 'Int' "
                                        + "but it was a 'String'",
                                List.of("post", "coercionError"), "DataFetchingException")), textPatch),
                errorThenText("list type mismatch", DOCUMENTS.text("deferred-errors-query-5"),
                        failedPatch(POST_PATH, nullField("typeMismatchError"), deferError(
                                "Can't resolve value (/post/typeMismatchError) : type mismatch error, expected type LIST",
                                List.of("post", "typeMismatchError"), "DataFetchingException")), textPatch),
                errorThenText("non-null error bubbles within its own patch", DOCUMENTS.text("deferred-errors-query-6"), failedPatch(POST_PATH, null, deferError(NULL_ERROR_MESSAGE,
                        List.of("post", "nonNullableError"), "NullValueInNonNullableField")), textPatch));
    }

    private static Arguments errorThenText(String scenario, String query, Map<String, Object> errorPatch,
                                           Map<String, Object> textPatch) {
        return Arguments.of(scenario, query, POST_ID_DATA, List.of(frame(true, errorPatch), frame(false, textPatch)));
    }

    private static String itemDeferQuery(String itemType) {
        return DOCUMENTS.text("item-defer-query-query").formatted(itemType);
    }

    private static GraphQL deferredPostGraphQL(CompletableFuture<String> text) {
        return deferredPostGraphQL(text, environment -> SUMMARY, CompletableFuture.completedFuture("world"));
    }

    private static GraphQL deferredPostGraphQL(CompletableFuture<String> text, DataFetcher<?> summary,
                                                CompletableFuture<String> hello) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query
                        .dataFetcher("post", environment -> POST_ID)
                        .dataFetcher("posts", environment -> List.of(POST_ID, Map.of("id", "1002"), Map.of("id", "1003")))
                        .dataFetcher("postById", environment -> Map.of("id", environment.<String>getArgument("id")))
                        .dataFetcher("hello", environment -> hello)
                        .dataFetcher("item", environment ->
                                Map.of("__typename", environment.<String>getArgument("type"), "id", "1001")))
                .type("Item", item -> item.typeResolver(environment -> {
                    Map<String, String> source = environment.getObject();
                    return environment.getSchema().getObjectType(source.get("__typename"));
                }))
                .type("Post", post -> post
                        .dataFetcher("summary", summary)
                        .dataFetcher("text", environment -> text)
                        .dataFetcher("latestComment", environment -> Map.of("title", "Comment title", "content", "Full content"))
                        .dataFetcher("resolvesToNull", environment -> null)
                        .dataFetcher("dataFetcherError", environment -> {
                            throw new IllegalStateException("Bang!!!");
                        })
                        .dataFetcher("dataAndError", environment -> DataFetcherResult.newResult()
                                .data("data").error(GraphqlErrorBuilder.newError().message("Bang!").build()).build())
                        .dataFetcher("coercionError", environment -> "Not a number")
                        .dataFetcher("typeMismatchError", environment -> Map.of("a", "A Map instead of a List"))
                        .dataFetcher("nonNullableError", environment -> null)
                        .dataFetcher("wordCount", environment -> 45999)
                        .dataFetcher("fieldWithDataLoader1", deferredLoad("fieldWithDataLoader1"))
                        .dataFetcher("fieldWithDataLoader2", deferredLoad("fieldWithDataLoader2")))
                .type("Page", page -> page
                        .dataFetcher("summary", environment -> "A page summary")
                        .dataFetcher("text", environment -> text.thenApply(ignored -> "The page full text")))
                .type("Mutation", mutation -> mutation.dataFetcher("addPost", environment -> POST_ID))
                .build();
        return ContractSchema.graphQL(DEFER_POST_SCHEMA, wiring);
    }

    private static DataFetcher<?> deferredLoad(String key) {
        return environment -> {
            Map<String, String> source = environment.getSource();
            return environment.<String, String>getDataLoader("deferred").load(source.get("id") + "-" + key);
        };
    }

    private static ExecutionInput deferPostRequest(String query, Map<String, Object> variables, boolean enabled) {
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(query).variables(variables);
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(enabled);
        return request.build();
    }

    private static IncrementalExecutionResult assertInitialPatchResult(ExecutionResult result, Map<String, Object> data) {
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification()).isEqualTo(Map.of("data", data, "hasNext", true));
        return (IncrementalExecutionResult) result;
    }

    private static List<Map<String, Object>> patchSpecifications(IncrementalExecutionResult result, int patchCount) {
        List<DelayedIncrementalPartialResult> frames = CollectingSubscriber.collect(result.getIncrementalItemPublisher());
        List<Boolean> continuation = Stream.concat(Stream.generate(() -> true).limit(patchCount - 1), Stream.of(false)).toList();
        assertThat(frames).extracting(DelayedIncrementalPartialResult::hasNext).containsExactlyElementsOf(continuation);
        assertThat(frames).allSatisfy(frame -> assertThat(frame.getIncremental()).hasSize(1));
        return frames.stream().map(frame -> frame.getIncremental().get(0).toSpecification()).toList();
    }

    private static Map<String, Object> frame(boolean hasNext, Map<String, Object> payload) {
        return Map.of("hasNext", hasNext, "incremental", List.of(payload));
    }

    private static Map<String, Object> patch(List<?> path, Map<String, Object> data) {
        return Map.of("path", path, "data", data);
    }

    private static Map<String, Object> labeledPatch(List<?> path, String label, Map<String, Object> data) {
        return Map.of("path", path, "label", label, "data", data);
    }

    private static Map<String, Object> failedPatch(List<?> path, Map<String, Object> data, Map<String, Object> error) {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("path", path);
        patch.put("data", data);
        patch.put("errors", List.of(error));
        return patch;
    }

    private static Map<String, Object> deferError(String message, List<String> path, String classification) {
        return Map.of("message", message, "path", path, "extensions", Map.of("classification", classification));
    }

    private static Map<String, Object> dataAndErrorSpecification() {
        return Map.of("message", "Bang!", "locations", List.of(), "extensions", Map.of("classification", "DataFetchingException"));
    }

    private static Map<String, Object> nullField(String field) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(field, null);
        return data;
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void repeatedFragmentsPreserveSiblingOrderAndNestedDeferScope(boolean incremental) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("repeated-fragments-preserve-sibling-order-and-nested-defer-scope-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("repeated-fragments-preserve-sibling-order-and-nested-defer-scope-query")).root(Map.of("name", "value"));
        GraphQL.unusualConfiguration(builder).incrementalSupport().enableIncrementalSupport(incremental);
        ExecutionInput input = builder.build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Map<String, Object> initial = result.getData();
        if (!incremental) {
            assertThat(result).isNotInstanceOf(IncrementalExecutionResult.class);
            assertThat(initial.keySet()).containsExactly("first", "middle", "inner", "afterInner", "last");
            return;
        }
        assertThat(initial.keySet()).containsExactly("first", "last");
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        IncrementalExecutionResult incrementalResult = (IncrementalExecutionResult) result;
        List<DelayedIncrementalPartialResult> patches = CollectingSubscriber.collect(incrementalResult.getIncrementalItemPublisher());
        assertThat(patches).extracting(DelayedIncrementalPartialResult::hasNext).containsExactly(true, false);
        List<Map<String, Object>> deferred = patches.stream().flatMap(patch -> patch.getIncremental().stream())
                .map(payload -> payload.toSpecification()).toList();
        assertThat(deferred).containsExactlyInAnyOrder(
                Map.of("label", "outer", "path", List.of(), "data", Map.of("middle", "value", "afterInner", "value")),
                Map.of("label", "inner", "path", List.of(), "data", Map.of("inner", "value")));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"reverse completion order", "concurrent completion", "off-thread subscription"})
    public void incrementalPatchesTerminateAfterAllDeferredResults(String scenario) {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        CompletableFuture<String> c = new CompletableFuture<>();
        GraphQL graphQL = independentDeferredFields(a, b, c);
        ExecutionInput input = deferredFieldsRequest();
        OperationEventSubscriber<DelayedIncrementalPartialResult> observer = new OperationEventSubscriber<>(Long.MAX_VALUE);

        ExecutionResult result = graphQL.execute(input);

        IncrementalExecutionResult incremental = assertDeferredInitial(result);
        Publisher<DelayedIncrementalPartialResult> patches = incremental.getIncrementalItemPublisher();
        boolean differentThread = "off-thread subscription".equals(scenario);
        if (differentThread) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                CompletableFuture.runAsync(() -> patches.subscribe(observer), executor).orTimeout(5, TimeUnit.SECONDS).join();
            } finally {
                executor.shutdownNow();
            }
        } else {
            patches.subscribe(observer);
        }
        boolean concurrent = "concurrent completion".equals(scenario);
        if (concurrent) {
            CompletableFuture.allOf(
                    CompletableFuture.runAsync(() -> a.complete("A")),
                    CompletableFuture.runAsync(() -> b.complete("B")),
                    CompletableFuture.runAsync(() -> c.complete("C"))).orTimeout(5, TimeUnit.SECONDS).join();
        } else {
            c.complete("C");
            b.complete("B");
            a.complete("A");
        }

        assertThat(observer.awaitTermination()).isNull();
        List<DelayedIncrementalPartialResult> delivered = observer.getValues();
        assertThat(delivered).extracting(DelayedIncrementalPartialResult::hasNext).containsExactly(true, true, false);
        List<Object> payloads = delivered.stream().map(DeliveryContractTest::patchData).toList();
        if (concurrent) {
            assertThat(payloads).containsExactlyInAnyOrder(Map.of("c", "C"), Map.of("b", "B"), Map.of("a", "A"));
            return;
        }
        assertThat(payloads).containsExactly(Map.of("c", "C"), Map.of("b", "B"), Map.of("a", "A"));
    }

    @Test
    public void incrementalPublisherStopsAfterADeferredExecutionFailure() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        CompletableFuture<String> c = new CompletableFuture<>();
        RuntimeException failure = new IllegalStateException("Bang");
        GraphQL graphQL = independentDeferredFields(a, b, c)
                .transform(builder -> builder.instrumentation(new FieldCompletionFailure("b", failure)));
        ExecutionInput input = deferredFieldsRequest();

        ExecutionResult result = graphQL.execute(input);

        OperationEventSubscriber<DelayedIncrementalPartialResult> observer = new OperationEventSubscriber<>(Long.MAX_VALUE);
        assertDeferredInitial(result).getIncrementalItemPublisher().subscribe(observer);
        c.complete("C");
        b.complete("B");

        assertThat(observer.awaitTermination()).hasRootCause(failure);
        assertThat(observer.getValues()).singleElement().extracting(DeliveryContractTest::patchData).isEqualTo(Map.of("c", "C"));
        a.complete("A");
        assertThat(observer.getValues()).hasSize(1);
    }

    @Test
    public void incrementalSubscriberCanCancelAfterTheFirstPatch() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        CompletableFuture<String> c = new CompletableFuture<>();
        GraphQL graphQL = independentDeferredFields(a, b, c);
        ExecutionInput input = deferredFieldsRequest();

        ExecutionResult result = graphQL.execute(input);

        OperationEventSubscriber<DelayedIncrementalPartialResult> observer = new OperationEventSubscriber<>(Long.MAX_VALUE);
        assertDeferredInitial(result).getIncrementalItemPublisher().subscribe(observer);
        c.complete("C");
        observer.cancel();
        b.complete("B");
        a.complete("A");

        assertThat(observer.getValues()).singleElement().satisfies(patch -> {
            assertThat(patch.hasNext()).isTrue();
            assertThat(patchData(patch)).isEqualTo(Map.of("c", "C"));
        });
    }

    @Test
    public void incrementalPublisherRejectsASecondSubscriber() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        CompletableFuture<String> c = new CompletableFuture<>();
        GraphQL graphQL = independentDeferredFields(a, b, c);
        ExecutionInput input = deferredFieldsRequest();

        ExecutionResult result = graphQL.execute(input);

        Publisher<DelayedIncrementalPartialResult> publisher = assertDeferredInitial(result).getIncrementalItemPublisher();
        OperationEventSubscriber<DelayedIncrementalPartialResult> first = new OperationEventSubscriber<>(Long.MAX_VALUE);
        OperationEventSubscriber<DelayedIncrementalPartialResult> second = new OperationEventSubscriber<>(Long.MAX_VALUE);
        publisher.subscribe(first);
        publisher.subscribe(second);
        c.complete("C");
        b.complete("B");
        a.complete("A");

        assertThat(second.awaitTermination()).hasMessage("This publisher only supports one subscriber");
        assertThat(second.getValues()).isEmpty();
        assertThat(first.awaitTermination()).isNull();
        assertThat(first.getValues()).extracting(DeliveryContractTest::patchData)
                .containsExactly(Map.of("c", "C"), Map.of("b", "B"), Map.of("a", "A"));
    }

    // Parameter sources

    private static Stream<Arguments> streamMappingFailures() {
        return Stream.of(
                arguments("asynchronous failure without source ordering", false, true),
                arguments("asynchronous failure with source ordering", true, true),
                arguments("synchronous failure without source ordering", false, false),
                arguments("synchronous failure with source ordering", true, false));
    }

    private static Stream<Arguments> subscriptionVariants() {
        return Stream.of(
                arguments("ten reactive streams events", false, 10, "message", false),
                arguments("ten Flow events", true, 10, "message", false),
                arguments("aliased reactive streams event", false, 1, "notification", false),
                arguments("aliased Flow event", true, 1, "notification", false),
                arguments("two reactive streams subscribers", false, 10, "message", true),
                arguments("two Flow subscribers", true, 10, "message", true));
    }

    // Fixtures and assertions

    private static GraphQL independentDeferredFields(CompletableFuture<String> a, CompletableFuture<String> b,
                                                     CompletableFuture<String> c) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("immediate", environment -> "value")
                .dataFetcher("a", environment -> a)
                .dataFetcher("b", environment -> b)
                .dataFetcher("c", environment -> c)).build();
        return ContractSchema.graphQL(DOCUMENTS.text("independent-deferred-fields-schema"), wiring);
    }

    private static ExecutionInput deferredFieldsRequest() {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(DOCUMENTS.text("deferred-fields-request-query"));
        GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(true);
        return input.build();
    }

    private static IncrementalExecutionResult assertDeferredInitial(ExecutionResult result) {
        assertSuccessfulData(result, Map.of("immediate", "value"));
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        IncrementalExecutionResult incremental = (IncrementalExecutionResult) result;
        assertThat(incremental.hasNext()).isTrue();
        return incremental;
    }

    private static Object patchData(DelayedIncrementalPartialResult result) {
        assertThat(result.getIncremental()).hasSize(1);
        DeferPayload patch = (DeferPayload) result.getIncremental().get(0);
        assertThat(patch.getPath()).isEmpty();
        assertThat(patch.getErrors()).isEmpty();
        return patch.getData();
    }

    private static void assertDeferredFailure(DeferPayload patch) {
        assertThat(patch.getLabel()).isEqualTo("failure");
        assertThat(patch.getPath()).containsExactly("article");
        assertThat(patch.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getPath()).containsExactly("article", "broken");
            assertThat(error.getMessage()).contains("deferred failure");
        });
    }

    private static void assertNoSubscriptionDispatchState(DataLoaderDispatchStrategy dispatcher) throws ReflectiveOperationException {
        Field field = dispatcher.getClass().getDeclaredField("alternativeCallContextMap");
        field.setAccessible(true);
        assertThat((Map<?, ?>) field.get(dispatcher)).isEmpty();
    }

    private static GraphQL reactiveQueryGraphQL(DataFetcher<?> fetcher) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("value", fetcher)).build();
        return ContractSchema.graphQL(DOCUMENTS.text("reactive-query-graph-ql-schema"), wiring);
    }

    private static <T> Object publisherInterface(Flow.Publisher<T> source, boolean flow) {
        return flow ? source : FlowAdapters.toPublisher(source);
    }

    private static Flow.Publisher<Object> failingPublisher(List<?> values, Throwable failure) {
        return subscriber -> {
            try (SubmissionPublisher<Object> publisher = new SubmissionPublisher<>(Runnable::run, Math.max(1, values.size()))) {
                publisher.subscribe(subscriber);
                values.forEach(publisher::submit);
                publisher.closeExceptionally(failure);
            }
        };
    }

    private static Flow.Publisher<Object> publisher(List<?> values) {
        return subscriber -> {
            try (SubmissionPublisher<Object> publisher = new SubmissionPublisher<>(Runnable::run, Math.max(1, values.size()))) {
                publisher.subscribe(subscriber);
                values.forEach(publisher::submit);
            }
        };
    }

    private static List<Map<String, String>> messages(int size) {
        return IntStream.range(0, size).mapToObj(index -> Map.of("sender", "sender" + index, "text", "text" + index)).toList();
    }

    private static DataFetcherResult<Object> messageEvent(Map<String, String> message, int index) {
        DataFetcherResult.Builder<Object> result = DataFetcherResult.newResult().data(message).localContext(index);
        if (index == 1) {
            result.error(GraphqlErrorBuilder.newError().message("event warning").build());
        }
        return result.build();
    }

    private static GraphQL subscriptionGraphQL(DataFetcher<?> source, DataFetcher<?> sender) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Subscription", type -> type.dataFetcher("message", source))
                .type("Message", type -> type.dataFetcher("sender", sender)).build();
        return ContractSchema.graphQL(SUBSCRIPTION_SCHEMA, wiring);
    }

    private static GraphQL subscriptionGraphQL(String field, DataFetcher<?> fetcher) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Subscription", type -> type.dataFetcher(field, fetcher)).build();
        return ContractSchema.graphQL(SUBSCRIPTION_SCHEMA, wiring);
    }

    private static List<Object> eventData(List<ExecutionResult> events) {
        events.forEach(event -> assertSuccessfulResult(event));
        return events.stream().map(event -> event.<Object>getData()).toList();
    }

    private static ExecutionInput deferredRequest(boolean enabled, boolean defer) {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(DEFERRED_QUERY)
                .operationName("Feed").variables(Map.of("later", defer));
        GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(enabled);
        return input.build();
    }

    private static GraphQL incrementalGraphQL(AtomicInteger deferredCalls) {
        String sdl = DOCUMENTS.text("incremental-graph-ql-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("post", environment -> Map.of("id", "1")))
                .type("Post", post -> post
                        .dataFetcher("summary", environment -> {
                            deferredCalls.incrementAndGet();
                            return "short summary";
                        })
                        .dataFetcher("failure", environment -> {
                            throw new IllegalStateException("deferred failure");
                        }))
                .build();
        return ContractSchema.graphQL(sdl, wiring);
    }
}

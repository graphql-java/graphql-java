package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.Internal;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.reactive.SubscriptionPublisher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeRuntimeWiring;
import io.reactivex.Flowable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.reactivestreams.Publisher;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class PublisherInteropContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/publisher-interop-documents.yaml");

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "Spock 1220, 10, newMessage, false",
            "Spock 1223, 1, newsFeed, false",
            "Spock 1226, 10, newMessage, true"
    })
    public void subscribesToRxJavaMessageStreams(String label, int eventCount, String key, boolean repeat) {
        var messages = IntStream.range(0, eventCount)
                .mapToObj(index -> Map.of("sender", "sender" + index, "text", "text" + index))
                .toList();
        var source = Flowable.fromIterable(messages);
        var roomId = new AtomicReference<Integer>();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Subscription", type -> type.dataFetcher("newMessage", environment -> {
            roomId.set(environment.getArgument("roomId"));
            return source;
        })).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("subscribes-to-rx-java-message-streams-schema"), wiring);
        var selection = key.equals("newMessage") ? key : key + ": newMessage";
        var input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("subscribes-to-rx-java-message-streams-query") + selection + DOCUMENTS.text("subscribes-to-rx-java-message-streams-query-2")).build();

        var result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(roomId).hasValue(123);
        var publisher = result.<Publisher<ExecutionResult>>getData();
        assertThat(publisher).isInstanceOf(SubscriptionPublisher.class);
        var expected = messages.stream().map(message -> Map.of(key, message)).toList();
        assertThat(eventData(publisher)).containsExactlyElementsOf(expected);
        if (repeat) {
            assertThat(eventData(publisher)).containsExactlyElementsOf(expected);
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "Spock 1643, false, false",
            "Spock 1644, true, false",
            "Spock 1645, false, true",
            "Spock 1646, true, true"
    })
    public void mapsEveryValueFromAnRxJavaRangeForEachSubscriber(String label, boolean ordered, boolean repeat) {
        var source = Flowable.range(0, 10);
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Subscription").dataFetcher("number", environment -> source))
                .type(TypeRuntimeWiring.newTypeWiring("NumberEvent").dataFetcher("value", environment ->
                        CompletableFuture.completedFuture(String.valueOf(environment.<Integer>getSource()))))
                .build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("maps-every-value-from-an-rx-java-range-for-each-subscriber-schema"), wiring);
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("maps-every-value-from-an-rx-java-range-for-each-subscriber-query"))
                .graphQLContext(Map.of(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, ordered)).build();

        var result = graphQL.execute(input);

        assertSuccessfulResult(result);
        var publisher = result.<Publisher<ExecutionResult>>getData();
        var expected = IntStream.range(0, 10)
                .mapToObj(index -> Map.of("number", Map.of("value", String.valueOf(index))))
                .toList();
        assertThat(eventData(publisher)).containsExactlyElementsOf(expected);
        if (repeat) {
            assertThat(eventData(publisher)).containsExactlyElementsOf(expected);
        }
    }

    private static List<Object> eventData(Publisher<ExecutionResult> publisher) {
        return CollectingSubscriber.collect(publisher).stream().map(result -> {
            assertSuccessfulResult(result);
            return result.<Object>getData();
        }).toList();
    }
}

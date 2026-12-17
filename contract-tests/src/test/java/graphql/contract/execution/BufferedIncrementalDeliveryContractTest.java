package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class BufferedIncrementalDeliveryContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/buffered-incremental-delivery-documents.yaml");
    @Test
    public void buffersValuesProducedBeforeTheDeferredSubscriberAttaches() {
        var words = List.of("Mary", "Had", "A", "Little", "Lamb");
        var stages = words.stream().collect(Collectors.toMap(word -> word, word -> new CompletableFuture<String>()));
        var starts = new AtomicInteger();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("value", environment -> {
            starts.incrementAndGet();
            return stages.get(environment.getArgument("text"));
        })).build();
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("buffers-values-produced-before-the-deferred-subscriber-attaches-schema"), wiring);
        var request = ExecutionInput.newExecutionInput(DOCUMENTS.text("buffers-values-produced-before-the-deferred-subscriber-attaches-query"));
        GraphQL.unusualConfiguration(request).incrementalSupport()
                .enableIncrementalSupport(true).enableEarlyIncrementalFieldExecution(true);
        var input = request.build();

        var result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of());
        assertThat(starts).hasValue(5);
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        var incremental = (IncrementalExecutionResult) result;
        words.forEach(word -> stages.get(word).complete(word));

        var deliveries = CollectingSubscriber.collect(incremental.getIncrementalItemPublisher());
        assertThat(deliveries).extracting(DelayedIncrementalPartialResult::hasNext).containsExactly(true, true, true, true, false);
        var data = deliveries.stream().flatMap(delivery -> delivery.getIncremental().stream())
                .map(payload -> payload.toSpecification().get("data")).toList();
        assertThat(data).containsExactlyElementsOf(List.of(Map.of("first", "Mary"), Map.of("second", "Had"),
                Map.of("third", "A"), Map.of("fourth", "Little"), Map.of("fifth", "Lamb")));
    }
}

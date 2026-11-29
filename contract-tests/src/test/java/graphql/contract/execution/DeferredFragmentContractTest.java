package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.OperationEventSubscriber;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class DeferredFragmentContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/deferred-fragment-documents.yaml");
    private static final String SCHEMA = DOCUMENTS.text("schema");

    @Test
    public void publishesTheCapturedDeferredFieldInALabeledPayload() {
        var graphQL = graphQL(RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = request(DOCUMENTS.text("publishes-the-captured-deferred-field-in-alabeled-payload-selection"));

        var result = graphQL.execute(input);

        var incremental = assertInitialResult(result);
        var patches = CollectingSubscriber.collect(incremental.getIncrementalItemPublisher());
        assertThat(patches).extracting(DelayedIncrementalPartialResult::toSpecification).containsExactly(
                expectedPatch(Map.of("field", "some data 1")));
    }

    @Test
    public void publishesDeferredFieldCallsTogetherAfterEveryFieldResolves() {
        var first = new CompletableFuture<String>();
        var second = new CompletableFuture<String>();
        var third = new CompletableFuture<String>();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Node", type -> type
                .dataFetcher("first", env -> first)
                .dataFetcher("second", env -> second)
                .dataFetcher("third", env -> third)).build();
        var graphQL = graphQL(wiring);
        ExecutionInput input = request(DOCUMENTS.text("publishes-deferred-field-calls-together-after-every-field-resolves-selection"));

        var result = graphQL.execute(input);

        var incremental = assertInitialResult(result);
        var subscriber = new OperationEventSubscriber<DelayedIncrementalPartialResult>(Long.MAX_VALUE);
        incremental.getIncrementalItemPublisher().subscribe(subscriber);
        second.complete("some data 2");
        first.complete("some data 1");
        assertThat(subscriber.getValues()).isEmpty();
        third.complete("some data 3");

        assertThat(subscriber.awaitTermination()).isNull();
        assertThat(subscriber.getValues()).extracting(DelayedIncrementalPartialResult::toSpecification).containsExactly(
                expectedPatch(Map.of("field1", "some data 1", "field2", "some data 2", "field3", "some data 3")));
    }

    @Test
    public void nullForANonNullFieldNullsTheWholeDeferredPayload() {
        var graphQL = graphQL(RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = request(DOCUMENTS.text("null-for-anon-null-field-nulls-the-whole-deferred-payload-selection"));

        var result = graphQL.execute(input);

        var incremental = assertInitialResult(result);
        var patches = CollectingSubscriber.collect(incremental.getIncrementalItemPublisher());
        assertThat(patches).singleElement().satisfies(frame -> {
            assertThat(frame.hasNext()).isFalse();
            assertThat(frame.getIncremental()).singleElement()
                    .isInstanceOfSatisfying(DeferPayload.class, DeferredFragmentContractTest::assertNonNullFailure);
        });
    }

    private static void assertNonNullFailure(DeferPayload payload) {
        assertThat(payload.<Object>getData()).isNull();
        assertThat(payload.getLabel()).isEqualTo("my-label");
        assertThat(payload.getPath()).containsExactly("path");
        assertThat(payload.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).contains("The field at path '/path/required' was declared as a non null type");
            assertThat(error.getErrorType()).isEqualTo(ErrorType.NullValueInNonNullableField);
            assertThat(error.getPath()).containsExactly("path", "required");
        });
    }

    private static GraphQL graphQL(RuntimeWiring wiring) {
        var withRoot = wiring.transform(builder -> builder.type("Query", type -> type.dataFetcher("node", environment ->
                Map.of("visible", "visible data", "first", "some data 1"))));
        return ContractSchema.graphQL(SCHEMA, withRoot);
    }

    private static ExecutionInput request(String deferredFields) {
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-query") + deferredFields + DOCUMENTS.text("request-query-2"));
        GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(true);
        return input.build();
    }

    private static IncrementalExecutionResult assertInitialResult(ExecutionResult result) {
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification()).isEqualTo(Map.of("data", Map.of("path", Map.of("visible", "visible data")), "hasNext", true));
        return (IncrementalExecutionResult) result;
    }

    private static Map<String, Object> expectedPatch(Map<String, Object> data) {
        return Map.of("hasNext", false, "incremental", List.of(Map.of("label", "my-label", "path", List.of("path"), "data", data)));
    }
}

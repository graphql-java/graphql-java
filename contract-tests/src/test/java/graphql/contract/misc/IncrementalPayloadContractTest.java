package graphql.contract.misc;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.execution.ResultPath;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.DelayedIncrementalPartialResultImpl;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.incremental.StreamPayload;
import org.junit.jupiter.api.Test;
import org.reactivestreams.FlowAdapters;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.SubmissionPublisher;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class IncrementalPayloadContractTest {
    private static final Map<String, Object> PERSON_DATA = Map.of(
            "person", Map.of("name", "Luke Skywalker", "films", List.of(Map.of("title", "A New Hope"))));
    private static final Map<Object, Object> EXTENSIONS = Map.of("some", "map");

    @Test
    public void deferredBuilderSerializesDataPathErrorsAndExtensions() {
        var payload = DeferPayload.newDeferredItem().data("twow is that a bee").path(List.of("hello"))
                .errors(new ArrayList<>()).addError(error("wow")).addErrors(List.of(error("yep")))
                .extensions(Map.of("echo", "Hello world")).build();

        var specification = payload.toSpecification();

        assertThat(specification).isEqualTo(Map.of("data", "twow is that a bee", "path", List.of("hello"),
                "errors", List.of(errorSpecification("wow"), errorSpecification("yep")),
                "extensions", Map.of("echo", "Hello world")));
    }

    @Test
    public void settingDeferredErrorsReplacesPreviouslyAddedErrors() {
        var payload = DeferPayload.newDeferredItem().data("twow is that a bee").path(ResultPath.fromList(List.of("test", "echo")))
                .addError(error("wow")).addErrors(List.of()).errors(List.of(error("yep")))
                .extensions(Map.of("echo", "Hello world")).build();

        var specification = payload.toSpecification();

        assertThat(specification).isEqualTo(Map.of("data", "twow is that a bee", "path", List.of("test", "echo"),
                "errors", List.of(errorSpecification("yep")), "extensions", Map.of("echo", "Hello world")));
    }

    @Test
    public void deferredPayloadEqualityAndHashCodeIncludeItsContents() {
        var payload = comparablePayload("1", "value1");
        var equivalent = comparablePayload("1", "value1");
        var different = comparablePayload("2", "value2");
        var differentExtensions = comparablePayload("1", "value2");

        assertThat(payload).isEqualTo(equivalent).hasSameHashCodeAs(equivalent)
                .isNotEqualTo(different).isNotEqualTo(differentExtensions);
        assertThat(payload.hashCode()).isNotEqualTo(different.hashCode()).isNotEqualTo(differentExtensions.hashCode());
    }

    @Test
    public void buildsAnIncrementalResultContainingDeferredAndStreamedPayloads() {
        var deferred = homeWorldPayload("homeWorldDefer");
        var first = filmsPayload("/person/films[1]", "The Empire Strikes Back");
        var second = filmsPayload("/person/films[2]", "Return of the Jedi");
        var result = IncrementalExecutionResultImpl.newIncrementalExecutionResult().data(PERSON_DATA)
                .hasNext(true).incremental(List.of(deferred, first, second)).extensions(EXTENSIONS).build();

        var specification = result.toSpecification();

        assertThat(specification).isEqualTo(Map.of(
                "data", PERSON_DATA, "extensions", EXTENSIONS, "hasNext", true, "incremental", List.of(
                        homeWorldSpecification("homeWorldDefer"),
                        Map.of("path", List.of("person", "films", 1), "label", "filmsStream",
                                "items", List.of(Map.of("title", "The Empire Strikes Back"))),
                        Map.of("path", List.of("person", "films", 2), "label", "filmsStream",
                                "items", List.of(Map.of("title", "Return of the Jedi"))))));
    }

    @Test
    public void buildsAndSerializesTheFinalDeferredPartialResult() {
        var result = DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems(List.of(homeWorldPayload("homeWorld"))).hasNext(false).extensions(EXTENSIONS).build();

        var specification = result.toSpecification();

        assertThat(specification).isEqualTo(Map.of("incremental", List.of(homeWorldSpecification("homeWorld")),
                "extensions", EXTENSIONS, "hasNext", false));
    }

    @Test
    public void copyingAnIncrementalResultRetainsItsDataErrorsAndPublisher() {
        try (var publisher = new SubmissionPublisher<DelayedIncrementalPartialResult>()) {
            var result = new IncrementalExecutionResultImpl.Builder().data(PERSON_DATA)
                    .incrementalItemPublisher(FlowAdapters.toPublisher(publisher)).hasNext(true)
                    .incremental(List.of(homeWorldPayload("homeWorldDefer"))).extensions(EXTENSIONS)
                    .addError(error("initial message")).build();

            var copy = new IncrementalExecutionResultImpl.Builder().from(result).build();

            assertThat(copy.getIncremental()).isEqualTo(result.getIncremental());
            assertThat(copy.getExtensions()).isEqualTo(result.getExtensions());
            assertThat(copy.getErrors()).isEqualTo(result.getErrors());
            assertThat(copy.getIncrementalItemPublisher()).isSameAs(result.getIncrementalItemPublisher());
            assertThat(copy.hasNext()).isEqualTo(result.hasNext());
            assertThat(copy.toSpecification()).isEqualTo(result.toSpecification());
        }
    }

    @Test
    public void transformsAnIncrementalResultAndPreservesItsDeferredPayloads() {
        var initial = IncrementalExecutionResultImpl.newIncrementalExecutionResult()
                .hasNext(true).incremental(List.of(homeWorldPayload("homeWorldDefer"))).build();

        var transformed = initial.transform(builder -> ((IncrementalExecutionResultImpl.Builder) builder)
                .addExtension("ext-key", "ext-value").hasNext(false));

        assertThat(transformed).isInstanceOfSatisfying(IncrementalExecutionResult.class, result -> {
            assertThat(result.getExtensions()).containsExactlyEntriesOf(Map.of("ext-key", "ext-value"));
            assertThat(result.getIncremental()).isEqualTo(initial.getIncremental());
            assertThat(result.hasNext()).isFalse();
        });
    }

    private static GraphQLError error(String message) {
        return GraphqlErrorBuilder.newError().message(message).build();
    }

    private static Map<String, Object> errorSpecification(String message) {
        return Map.of("message", message, "locations", List.of(), "extensions", Map.of("classification", "DataFetchingException"));
    }

    private static DeferPayload comparablePayload(String suffix, String extension) {
        return DeferPayload.newDeferredItem().data("data" + suffix).path(List.of("path" + suffix)).label("label" + suffix)
                .errors(List.of(error("message" + suffix))).extensions(Map.of("key", extension)).build();
    }

    private static DeferPayload homeWorldPayload(String label) {
        return DeferPayload.newDeferredItem().label(label).path(ResultPath.parse("/person"))
                .data(Map.of("homeWorld", "Tatooine")).build();
    }

    private static Map<String, Object> homeWorldSpecification(String label) {
        return Map.of("path", List.of("person"), "label", label, "data", Map.of("homeWorld", "Tatooine"));
    }

    private static StreamPayload filmsPayload(String path, String title) {
        return StreamPayload.newStreamedItem().label("filmsStream").path(ResultPath.parse(path))
                .items(List.of(Map.of("title", title))).build();
    }
}

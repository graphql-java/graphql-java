package graphql.contract.misc;

import graphql.Internal;
import graphql.execution.ResultPath;
import graphql.incremental.StreamPayload;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static graphql.GraphqlErrorBuilder.newError;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class StreamPayloadContractTest {
    @Test
    public void includesNullItemsAndPathInTheSpecification() {
        var payload = StreamPayload.newStreamedItem().items(null).build();

        assertThat(payload.toSpecification()).hasSize(2).containsEntry("items", null).containsEntry("path", null);
    }

    @Test
    public void serializesBuiltPayloadsIncludingErrorsAndExtensions() {
        var payload = StreamPayload.newStreamedItem().items(List.of("twow is that a bee")).path(List.of("hello"))
                .errors(new ArrayList<>()).addError(newError().message("wow").build())
                .addErrors(List.of(newError().message("yep").build())).extensions(Map.of("echo", "Hello world")).build();

        assertThat(payload.toSpecification()).isEqualTo(Map.of(
                "items", List.of("twow is that a bee"), "path", List.of("hello"),
                "errors", List.of(error("wow"), error("yep")), "extensions", Map.of("echo", "Hello world")));
    }

    @Test
    public void replacingErrorsDropsPreviouslyAddedErrors() {
        var payload = StreamPayload.newStreamedItem().items(List.of("twow is that a bee"))
                .path(ResultPath.fromList(List.of("test", "echo"))).addError(newError().message("wow").build())
                .addErrors(List.of()).errors(List.of(newError().message("yep").build()))
                .extensions(Map.of("echo", "Hello world")).build();

        assertThat(payload.toSpecification()).isEqualTo(Map.of(
                "items", List.of("twow is that a bee"), "path", List.of("test", "echo"),
                "errors", List.of(error("yep")), "extensions", Map.of("echo", "Hello world")));
    }

    @Test
    public void comparesPayloadsByTheirContents() {
        var actual = payload(List.of("test1"), List.of("test", "echo"), "label1", "error1", "1");
        var equal = payload(List.of("test1"), List.of("test", "echo"), "label1", "error1", "1");
        var unequal = payload(List.of("test2", "test3"), List.of("test", "echo", "foo"), "label2", "error2", "2");
        var similar = payload(List.of("test2", "test3"), List.of("test", "echo", "foo"), "label1", "error1", "2");

        assertThat(actual).isEqualTo(equal).hasSameHashCodeAs(equal).isNotEqualTo(unequal).isNotEqualTo(similar);
        assertThat(actual.hashCode()).isNotIn(unequal.hashCode(), similar.hashCode());
    }

    private static Map<String, Object> error(String message) {
        return Map.of("message", message, "locations", List.of(), "extensions", Map.of("classification", "DataFetchingException"));
    }

    private static StreamPayload payload(List<Object> items, List<Object> path, String label, String error, String echo) {
        return StreamPayload.newStreamedItem().items(items).path(path).label(label)
                .errors(List.of(newError().message(error).build())).extensions(Map.of("echo", echo)).build();
    }
}

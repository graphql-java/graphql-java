package graphql.contract.misc;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.relay.Relay;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class RelayContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/relay-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("localIds")
    public void globalIdsRoundTripAcrossTheNodeLookup(String scenario, String id, String encodedId) {
        Relay relay = new Relay();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("global-ids-round-trip-across-the-node-lookup-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("object", environment ->
                        Map.of("id", relay.toGlobalId("Type", environment.<String>getArgument("id"))))
                .dataFetcher("node", environment -> {
                    String globalId = environment.getArgument("id");
                    Relay.ResolvedGlobalId decoded = relay.fromGlobalId(globalId);
                    return Map.of("id", globalId, "type", decoded.getType(), "localId", decoded.getId());
                })).build());
        ExecutionInput encode = ExecutionInput.newExecutionInput(DOCUMENTS.text("global-ids-round-trip-across-the-node-lookup-query"))
                .variables(Map.of("id", id)).build();

        ExecutionResult encoded = graphQL.execute(encode);

        assertSuccessfulData(encoded, Map.of("object", Map.of("id", encodedId)));
        String globalId = encoded.<Map<String, Map<String, String>>>getData().get("object").get("id");
        assertThat(URLEncoder.encode(globalId, StandardCharsets.UTF_8)).isEqualTo(globalId);
        ExecutionInput decode = ExecutionInput.newExecutionInput(DOCUMENTS.text("global-ids-round-trip-across-the-node-lookup-query-2"))
                .variables(Map.of("id", globalId)).build();

        ExecutionResult decoded = graphQL.execute(decode);

        assertSuccessfulData(decoded, Map.of("node", Map.of("id", globalId, "type", "Type", "localId", id)));
    }

    private static Stream<Arguments> localIds() {
        return Stream.of(
                Arguments.of("null spelling", "null", "VHlwZTpudWxs"),
                Arguments.of("empty", "", "VHlwZTo"),
                Arguments.of("one", "1", "VHlwZTox"),
                Arguments.of("ninety-nine", "99", "VHlwZTo5OQ"),
                Arguments.of("letters", "abc", "VHlwZTphYmM"),
                Arguments.of("punctuation", ".,-:;_=?()/&%$§!", "VHlwZTouLC06O189PygpLyYlJMKnIQ"),
                Arguments.of("tilde", "~abc", "VHlwZTp-YWJj"),
                Arguments.of("question mark", "?_graphql", "VHlwZTo_X2dyYXBocWw"));
    }
}

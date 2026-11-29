package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.StarWarsContractFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class StarWarsContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/star-wars-documents.yaml");

    private static final GraphQL GRAPH_QL = StarWarsContractFixture.graphQL();

    @ParameterizedTest(name = "{0}")
    @MethodSource("starWarsQueryCases")
    public void resolvesStarWarsSelections(String scenario, String operation,
            Map<String, Object> variables, Map<String, Object> expected) {
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).build();

        ExecutionResult result = GRAPH_QL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("starWarsIntrospectionCases")
    public void returnsStarWarsSchemaMetadata(String scenario, String operation, Map<String, Object> expected) {
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).build();

        ExecutionResult result = GRAPH_QL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @Test
    public void executesTheStandardIntrospectionQuery() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("standard-introspection-query")).build();

        ExecutionResult result = GRAPH_QL.execute(input);

        assertSuccessfulResult(result);
        Map<String, Map<String, Object>> data = result.getData();
        assertThat(data).containsOnlyKeys("__schema");
        Map<String, Object> schema = data.get("__schema");
        assertThat(schema).hasSize(5);
        assertThat(schema).containsEntry("queryType", Map.of("name", "QueryType"))
                .containsEntry("mutationType", Map.of("name", "MutationType"))
                .containsEntry("subscriptionType", null);
        assertThat((List<?>) schema.get("types")).hasSize(17);
        assertThat((List<?>) schema.get("directives")).hasSize(7);
    }

    private static Stream<Arguments> starWarsIntrospectionCases() {
        return Stream.of(
                arguments("schema type names", DOCUMENTS.text("star-wars-introspection-cases-query"),
                        Map.of(
                            "__schema", Map.of(
                                "types", List.of(
                                    Map.of("name", "Boolean"),
                                    Map.of("name", "Character"),
                                    Map.of("name", "Droid"),
                                    Map.of("name", "Episode"),
                                    Map.of("name", "Human"),
                                    Map.of("name", "HumanInput"),
                                    Map.of("name", "MutationType"),
                                    Map.of("name", "QueryType"),
                                    Map.of("name", "String"),
                                    Map.of("name", "__Directive"),
                                    Map.of("name", "__DirectiveLocation"),
                                    Map.of("name", "__EnumValue"),
                                    Map.of("name", "__Field"),
                                    Map.of("name", "__InputValue"),
                                    Map.of("name", "__Schema"),
                                    Map.of("name", "__Type"),
                                    Map.of("name", "__TypeKind"))))),
                arguments("root query type", DOCUMENTS.text("star-wars-introspection-cases-query-2"),
                        Map.of("__schema", Map.of("queryType", Map.of("name", "QueryType")))),
                arguments("named type", DOCUMENTS.text("star-wars-introspection-cases-query-3"),
                        Map.of("__type", Map.of("name", "Droid"))),
                arguments("object type kind", DOCUMENTS.text("star-wars-introspection-cases-query-4"),
                        Map.of("__type", Map.of("name", "Droid", "kind", "OBJECT"))),
                arguments("interface type kind", DOCUMENTS.text("star-wars-introspection-cases-query-5"),
                        Map.of("__type", Map.of("name", "Character", "kind", "INTERFACE"))),
                arguments("object fields", DOCUMENTS.text("star-wars-introspection-cases-query-6"),
                        Map.of(
                            "__type", Map.of(
                                "name", "Droid",
                                "fields", List.of(
                                    Map.of(
                                        "name", "appearsIn",
                                        "type", nullableMap("name", null, "kind", "LIST")),
                                    Map.of(
                                        "name", "friends",
                                        "type", nullableMap("name", null, "kind", "LIST")),
                                    Map.of("name", "id", "type", nullableMap("name", null, "kind", "NON_NULL")),
                                    Map.of("name", "name", "type", Map.of("name", "String", "kind", "SCALAR")),
                                    Map.of(
                                        "name", "primaryFunction",
                                        "type", Map.of("name", "String", "kind", "SCALAR")))))),
                arguments("wrapped object fields", DOCUMENTS.text("star-wars-introspection-cases-query-7"),
                        Map.of(
                            "__type", Map.of(
                                "name", "Droid",
                                "fields", List.of(
                                    Map.of(
                                        "name", "appearsIn",
                                        "type", nullableMap(
                                            "name", null,
                                            "kind", "LIST",
                                            "ofType", Map.of("name", "Episode", "kind", "ENUM"))),
                                    Map.of(
                                        "name", "friends",
                                        "type", nullableMap(
                                            "name", null,
                                            "kind", "LIST",
                                            "ofType", Map.of("name", "Character", "kind", "INTERFACE"))),
                                    Map.of(
                                        "name", "id",
                                        "type", nullableMap(
                                            "name", null,
                                            "kind", "NON_NULL",
                                            "ofType", Map.of("name", "String", "kind", "SCALAR"))),
                                    Map.of(
                                        "name", "name",
                                        "type", nullableMap("name", "String", "kind", "SCALAR", "ofType", null)),
                                    Map.of(
                                        "name", "primaryFunction",
                                        "type", nullableMap("name", "String", "kind", "SCALAR", "ofType", null)))))),
                arguments("root field arguments", DOCUMENTS.text("star-wars-introspection-cases-query-8"),
                        Map.of(
                            "__schema", Map.of(
                                "queryType", Map.of(
                                    "fields", List.of(
                                        Map.of(
                                            "name", "droid",
                                            "args", List.of(
                                                nullableMap(
                                                    "name", "id",
                                                    "description", "id of the droid",
                                                    "type", nullableMap(
                                                        "kind", "NON_NULL",
                                                        "name", null,
                                                        "ofType", Map.of("kind", "SCALAR", "name", "String")),
                                                    "defaultValue", null))),
                                        Map.of(
                                            "name", "hero",
                                            "args", List.of(
                                                nullableMap(
                                                    "name", "episode",
                                                    "description", "If omitted, returns the hero of the whole saga. If provided, returns the hero of that particular episode.",
                                                    "type", nullableMap("kind", "ENUM", "name", "Episode", "ofType", null),
                                                    "defaultValue", null))),
                                        Map.of(
                                            "name", "human",
                                            "args", List.of(
                                                nullableMap(
                                                    "name", "id",
                                                    "description", "id of the human",
                                                    "type", nullableMap(
                                                        "kind", "NON_NULL",
                                                        "name", null,
                                                        "ofType", Map.of("kind", "SCALAR", "name", "String")),
                                                    "defaultValue", null)))))))),
                arguments("object description", DOCUMENTS.text("star-wars-introspection-cases-query-9"),
                        Map.of(
                            "__type", Map.of(
                                "name", "Droid",
                                "description", "A mechanical creature in the Star Wars universe."))));
    }

    private static Stream<Arguments> starWarsQueryCases() {
        return Stream.of(
                arguments("hero name", DOCUMENTS.text("star-wars-query-cases-query"),
                        Map.of(),
                        Map.of("hero", Map.of("name", "R2-D2"))),
                arguments("hero friends", DOCUMENTS.text("star-wars-query-cases-query-2"),
                        Map.of(),
                        Map.of(
                            "hero", Map.of(
                                "id", "2001",
                                "name", "R2-D2",
                                "friends", List.of(
                                    Map.of("name", "Luke Skywalker"),
                                    Map.of("name", "Han Solo"),
                                    Map.of("name", "Leia Organa"))))),
                arguments("friends of friends", DOCUMENTS.text("star-wars-query-cases-query-3"),
                        Map.of(),
                        Map.of(
                            "hero", Map.of(
                                "name", "R2-D2",
                                "friends", List.of(
                                    Map.of(
                                        "name", "Luke Skywalker",
                                        "appearsIn", List.of("NEWHOPE", "EMPIRE", "JEDI"),
                                        "friends", List.of(
                                            Map.of("name", "Han Solo"),
                                            Map.of("name", "Leia Organa"),
                                            Map.of("name", "C-3PO"),
                                            Map.of("name", "R2-D2"))),
                                    Map.of(
                                        "name", "Han Solo",
                                        "appearsIn", List.of("NEWHOPE", "EMPIRE", "JEDI"),
                                        "friends", List.of(
                                            Map.of("name", "Luke Skywalker"),
                                            Map.of("name", "Leia Organa"),
                                            Map.of("name", "R2-D2"))),
                                    Map.of(
                                        "name", "Leia Organa",
                                        "appearsIn", List.of("NEWHOPE", "EMPIRE", "JEDI"),
                                        "friends", List.of(
                                            Map.of("name", "Luke Skywalker"),
                                            Map.of("name", "Han Solo"),
                                            Map.of("name", "C-3PO"),
                                            Map.of("name", "R2-D2"))))))),
                arguments("literal human ID", DOCUMENTS.text("star-wars-query-cases-query-4"),
                        Map.of(),
                        Map.of("human", Map.of("name", "Luke Skywalker"))),
                arguments("variable human ID", DOCUMENTS.text("star-wars-query-cases-query-5"),
                        Map.of("someId", "1000"),
                        Map.of("human", Map.of("name", "Luke Skywalker"))),
                arguments("unknown ID", DOCUMENTS.text("star-wars-query-cases-query-6"),
                        Map.of("id", "not a valid id"),
                        singletonMap("human", null)),
                arguments("aliased human", DOCUMENTS.text("star-wars-query-cases-query-7"),
                        Map.of(),
                        Map.of("luke", Map.of("name", "Luke Skywalker"))),
                arguments("two aliases", DOCUMENTS.text("star-wars-query-cases-query-8"),
                        Map.of(),
                        Map.of("luke", Map.of("name", "Luke Skywalker"), "leia", Map.of("name", "Leia Organa"))),
                arguments("shared selection shape", DOCUMENTS.text("star-wars-query-cases-query-9"),
                        Map.of(),
                        Map.of(
                            "luke", Map.of("name", "Luke Skywalker", "homePlanet", "Tatooine"),
                            "leia", Map.of("name", "Leia Organa", "homePlanet", "Alderaan"))),
                arguments("named fragment", DOCUMENTS.text("star-wars-query-cases-query-10"),
                        Map.of(),
                        Map.of(
                            "luke", Map.of("name", "Luke Skywalker", "homePlanet", "Tatooine"),
                            "leia", Map.of("name", "Leia Organa", "homePlanet", "Alderaan"))),
                arguments("runtime type name", DOCUMENTS.text("star-wars-query-cases-query-11"),
                        Map.of(),
                        Map.of("hero", Map.of("__typename", "Droid", "name", "R2-D2"))));
    }

    private static Map<String, Object> nullableMap(Object... entries) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            data.put((String) entries[index], entries[index + 1]);
        }
        return data;
    }
}

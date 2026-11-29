package graphql.contract.schema;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractMappedValue;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.RenameQueryField;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.MapEnumValuesProvider;
import graphql.schema.idl.NaturalEnumValuesProvider;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.visibility.BlockedFields;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class GeneratedSchemaContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/generated-schema-documents.yaml");
    private static final String STAR_WARS_SCHEMA = DOCUMENTS.text("star-wars-schema");
    private static final String LUKE = "1000";
    private static final String HAN = "1002";
    private static final String LEIA = "1003";
    private static final String THREEPIO = "2000";
    private static final String ARTOO = "2001";
    private static final List<String> EPISODES = List.of("NEWHOPE", "EMPIRE", "JEDI");
    private static final Map<String, Map<String, Object>> CREW = Map.of(
            LUKE, crew("1000", "Luke Skywalker", "Tatooine", List.of(HAN, LEIA, THREEPIO, ARTOO)),
            HAN, crew("1002", "Han Solo", "Corellia", List.of(LUKE, LEIA, ARTOO)),
            LEIA, crew("1003", "Leia Organa", "Alderaan", List.of(LUKE, HAN, THREEPIO, ARTOO)),
            THREEPIO, crew("2000", "C-3PO", "", List.of(LUKE, HAN, LEIA, ARTOO)),
            ARTOO, crew("2001", "R2-D2", "", List.of(LUKE, HAN, LEIA)));

    @ParameterizedTest(name = "{0}")
    @MethodSource("starWarsOperations")
    public void generatedStarWarsSchemaResolvesSelections(String scenario, String query, Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(STAR_WARS_SCHEMA, starWarsWiring());
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("generatedDefaults")
    public void generatedArgumentDefaultsReachTheOperationFetcher(String scenario, String schema, Map<String, Object> expected) {
        AtomicReference<Map<String, Object>> arguments = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(schema, RuntimeWiring.newRuntimeWiring().type("Query", query ->
                query.dataFetcher("field", environment -> {
                    arguments.set(environment.getArguments());
                    return "resolved";
                })).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("generated-argument-defaults-reach-the-operation-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", "resolved"));
        assertThat(arguments.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("enumProviders")
    public void generatedEnumValueProvidersSupplyTheResolversMappedValues(
            String scenario, RuntimeWiring.Builder wiring, List<?> expected) {
        AtomicReference<Map<String, Object>> arguments = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("generated-enum-value-providers-supply-the-resolvers-mapped-values-schema"),
                wiring.type("Query", query -> query.dataFetcher("all", environment -> {
                    arguments.set(environment.getArguments());
                    return true;
                })).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("generated-enum-value-providers-supply-the-resolvers-mapped-values-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("all", true));
        assertThat(arguments.get()).isEqualTo(Map.of("a", expected.get(0), "b", expected.get(1), "c", expected.get(2)));
    }

    @Test
    public void seededCodeRegistryVisibilityStillRejectsHiddenFields() {
        BlockedFields blocked = BlockedFields.newBlock().addPattern("User\\.ssn").build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry().fieldVisibility(blocked).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("seeded-code-registry-visibility-still-rejects-hidden-fields-schema"),
                RuntimeWiring.newRuntimeWiring().codeRegistry(registry).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("seeded-code-registry-visibility-still-rejects-hidden-fields-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(graphQL.getGraphQLSchema().getCodeRegistry().getFieldVisibility()).isSameAs(blocked);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.FieldUndefined);
            assertThat(error.getMessage()).contains("Field 'ssn' in type 'User' is undefined");
        });
    }

    @Test
    public void copiedSchemaStillResolvesInterfaceFields() {
        GraphQL original = ContractSchema.graphQL(DOCUMENTS.text("copied-schema-still-resolves-interface-fields-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("foo", environment -> Map.of("id", "abc")))
                .type("Node", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Foo"))).build());
        GraphQLSchema copy = original.getGraphQLSchema().transform(builder -> {
        });
        GraphQL copied = GraphQL.newGraphQL(copy).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("copied-schema-still-resolves-interface-fields-query")).build();

        ExecutionResult first = original.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();
        ExecutionResult second = copied.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(first, Map.of("foo", Map.of("id", "abc")));
        assertSuccessfulData(second, Map.of("foo", Map.of("id", "abc")));
    }

    @ParameterizedTest(name = "programmatic={0}")
    @ValueSource(booleans = {true, false})
    public void renamedFieldUsesTheFetcherAtItsNewCoordinates(boolean programmatic) {
        DataFetcher<String> fetcher = environment -> "bar";
        GraphQL original = programmatic ? programmaticFoo(fetcher) : ContractSchema.graphQL(DOCUMENTS.text("renamed-field-uses-the-fetcher-at-its-new-coordinates-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("foo", fetcher)).build());
        GraphQLSchema transformedSchema = SchemaTransformer.transformSchema(original.getGraphQLSchema(),
                new RenameQueryField(programmatic ? null : fetcher));
        if (programmatic) {
            GraphQLCodeRegistry newRegistry = original.getGraphQLSchema().getCodeRegistry()
                    .transform(registry -> registry.dataFetcher(coordinates("Query", "fooChanged"), fetcher));
            transformedSchema = transformedSchema.transform(builder -> builder.codeRegistry(newRegistry));
        }
        GraphQL transformed = GraphQL.newGraphQL(transformedSchema).build();
        ExecutionInput before = ExecutionInput.newExecutionInput(DOCUMENTS.text("renamed-field-uses-the-fetcher-at-its-new-coordinates-query")).build();
        ExecutionInput after = ExecutionInput.newExecutionInput(DOCUMENTS.text("renamed-field-uses-the-fetcher-at-its-new-coordinates-query-2")).build();

        ExecutionResult first = original.execute(before);
        ExecutionResult second = transformed.execute(after);

        assertSuccessfulData(first, Map.of("foo", "bar"));
        assertSuccessfulData(second, Map.of("fooChanged", "bar"));
    }

    private static Stream<Arguments> starWarsOperations() {
        return Stream.of(
                Arguments.of("default hero", DOCUMENTS.text("star-wars-operations-query"),
                        Map.of("hero", Map.of("name", "R2-D2"))),
                Arguments.of("friends of friends", DOCUMENTS.text("star-wars-operations-query-2"), Map.of("hero", Map.of("name", "R2-D2", "friends", List.of(
                        friend("Luke Skywalker", "Han Solo", "Leia Organa", "C-3PO", "R2-D2"),
                        friend("Han Solo", "Luke Skywalker", "Leia Organa", "R2-D2"),
                        friend("Leia Organa", "Luke Skywalker", "Han Solo", "C-3PO", "R2-D2"))))),
                Arguments.of("two aliases", DOCUMENTS.text("star-wars-operations-query-3"), Map.of("luke", Map.of("name", "Luke Skywalker"), "leia", Map.of("name", "Leia Organa"))),
                Arguments.of("shared named fragment", DOCUMENTS.text("star-wars-operations-query-4"), Map.of("luke", Map.of("name", "Luke Skywalker", "homePlanet", "Tatooine"),
                        "leia", Map.of("name", "Leia Organa", "homePlanet", "Alderaan"))));
    }

    private static Stream<Arguments> generatedDefaults() {
        return Stream.of(
                Arguments.of("scalar and list defaults", DOCUMENTS.text("generated-defaults-schema"),
                        Map.of("arg1", 10, "arg2", List.of(20))),
                Arguments.of("absent nullable default", DOCUMENTS.text("generated-defaults-schema-2"), Map.of()),
                Arguments.of("input object default", DOCUMENTS.text("generated-defaults-schema-3"), Map.of("arg", Map.of("str", "string", "num", 100))),
                Arguments.of("input object with enum default", DOCUMENTS.text("generated-defaults-schema-4"), Map.of("arg", Map.of("value", "ONE"))));
    }

    private static Stream<Arguments> enumProviders() {
        return Stream.of(
                Arguments.of("natural enum provider", RuntimeWiring.newRuntimeWiring().type("Enum", type ->
                        type.enumValues(new NaturalEnumValuesProvider<>(ContractMappedValue.class))),
                        List.of(ContractMappedValue.A, ContractMappedValue.B, ContractMappedValue.C)),
                Arguments.of("map enum provider", RuntimeWiring.newRuntimeWiring().type("Enum", type ->
                        type.enumValues(new MapEnumValuesProvider(Map.of("A", 11, "B", 12, "C", 13)))), List.of(11, 12, 13)),
                Arguments.of("default enum provider", RuntimeWiring.newRuntimeWiring(), List.of("A", "B", "C")));
    }

    private static Map<String, Object> crew(String id, String name, String homePlanet, List<String> friends) {
        return Map.of("id", id, "name", name, "homePlanet", homePlanet, "friends", friends, "appearsIn", EPISODES);
    }

    private static Map<String, Object> friend(String name, String... friends) {
        return Map.of("name", name, "appearsIn", EPISODES, "friends",
                Stream.of(friends).map(friend -> Map.of("name", friend)).toList());
    }

    private static RuntimeWiring starWarsWiring() {
        DataFetcher<?> friends = environment -> environment.<Map<String, List<String>>>getSource().get("friends")
                .stream().map(CREW::get).toList();
        return RuntimeWiring.newRuntimeWiring().type("QueryType", type -> type
                        .dataFetcher("hero", environment -> CREW.get(ARTOO))
                        .dataFetcher("human", environment -> CREW.get(environment.<String>getArgument("id")))
                        .dataFetcher("droid", environment -> CREW.get(environment.<String>getArgument("id"))))
                .type("Character", type -> type.typeResolver(environment ->
                        environment.getSchema().getObjectType(environment.<Map<String, String>>getObject().get("id").startsWith("2")
                                ? "Droid" : "Human")))
                .type("Human", type -> type.dataFetcher("friends", friends))
                .type("Droid", type -> type.dataFetcher("friends", friends)).build();
    }

    private static GraphQL programmaticFoo(DataFetcher<String> fetcher) {
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(GraphQLFieldDefinition.newFieldDefinition().name("foo").type(GraphQLString)).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(coordinates("Query", "foo"), fetcher).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
    }
}

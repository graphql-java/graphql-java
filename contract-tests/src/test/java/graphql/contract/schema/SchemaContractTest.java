package graphql.contract.schema;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLException;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.NamedOperationWiring;
import graphql.contract.helper.OperationFieldWiring;
import graphql.contract.helper.ScopedFieldVisibility;
import graphql.relay.Relay;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.CombinedWiringFactory;
import graphql.schema.idl.NaturalEnumValuesProvider;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.visibility.BlockedFields;
import graphql.schema.visibility.GraphqlFieldVisibility;
import graphql.validation.OperationValidationRule;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static graphql.ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT;
import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.schema.visibility.NoIntrospectionGraphqlFieldVisibility.NO_INTROSPECTION_FIELD_VISIBILITY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class SchemaContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-documents.yaml");
    private static final String STANDARD_INTROSPECTION_QUERY = DOCUMENTS.text("standard-introspection-query");

    private static final GraphQL INTROSPECTION_GRAPHQL = introspectionGraphQL();

    @Test
    public void introspectionOnlyExposesDeprecatedDirectivesWhenRequested() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("introspection-only-exposes-deprecated-directives-when-requested-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-only-exposes-deprecated-directives-when-requested-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Map<String, Map<String, List<Map<String, Object>>>> data = result.getData();
        Map<String, List<Map<String, Object>>> schema = data.get("__schema");
        assertThat(schema.get("defaultDirectives")).extracting(directive -> directive.get("name"))
                .contains("active").doesNotContain("old");
        assertThat(schema.get("allDirectives")).filteredOn(directive -> "old".equals(directive.get("name")))
                .singleElement().satisfies(directive -> assertThat(directive)
                        .containsEntry("isDeprecated", true).containsEntry("deprecationReason", "Use @active"));
        assertThat(schema.get("allDirectives")).filteredOn(directive -> "deprecated".equals(directive.get("name")))
                .singleElement().satisfies(directive -> {
                    assertThat(directive).containsEntry("description", "Marks an element of a GraphQL schema as no longer supported.");
                    assertThat(directive.get("locations")).asInstanceOf(LIST).contains("DIRECTIVE_DEFINITION");
                });
    }

    @Test
    public void introspectionShowsOneOfInputMetadata() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-shows-one-of-input-metadata-query")).build();

        ExecutionResult result = INTROSPECTION_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("kind", "INPUT_OBJECT", "isOneOf", true)));
    }

    @Test
    public void introspectionShowsSpecifiedByUrl() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-shows-specified-by-url-query")).build();

        ExecutionResult result = INTROSPECTION_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("name", "URL", "kind", "SCALAR", "specifiedByURL", "https://example.com/URL")));
    }

    @Test
    public void introspectionShowsArgumentDefaultValue() {
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("introspection-shows-argument-default-value-query")).build();

        ExecutionResult result = INTROSPECTION_GRAPHQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData())
                .extractingByKey("__type", MAP)
                .extractingByKey("fields", LIST)
                .first(MAP)
                .extractingByKey("args", LIST)
                .hasOnlyElementsOfType(Map.class)
                .anySatisfy(argument -> assertThat(argument).asInstanceOf(MAP)
                        .containsEntry("name", "defaulted").containsEntry("defaultValue", "42"));
    }

    @Test
    public void hiddenFieldsAreAbsentFromIntrospectionAndRejectedByValidation() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .fieldVisibility(BlockedFields.newBlock().addPattern("Query\\.hidden").build())
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("hidden-fields-are-absent-from-introspection-and-rejected-by-validation-schema"), wiring);
        ExecutionInput introspection = ExecutionInput.newExecutionInput(DOCUMENTS.text("hidden-fields-are-absent-from-introspection-and-rejected-by-validation-query")).build();
        ExecutionInput hiddenField = ExecutionInput.newExecutionInput(DOCUMENTS.text("hidden-fields-are-absent-from-introspection-and-rejected-by-validation-query-2")).build();

        ExecutionResult introspected = graphQL.execute(introspection);
        ExecutionResult rejected = graphQL.execute(hiddenField);

        assertSuccessfulData(introspected, Map.of("__type", Map.of("fields", List.of(Map.of("name", "visible")))));
        assertRequestError(rejected);
        assertThat(rejected.getErrors()).singleElement()
                .isInstanceOfSatisfying(ValidationError.class, error ->
                        assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.FieldUndefined));
    }

    @ParameterizedTest(name = "{0} with blocked fields {1}")
    @MethodSource("visibilityCases")
    public void introspectionReportsOnlyVisibleFields(String type, List<String> blocked, String key,
                                                      List<String> expectedFields) {
        GraphQL graphQL = visibilityGraphQL(BlockedFields.newBlock().addPatterns(blocked).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData())
                .extractingByKey("__schema", MAP).extractingByKey("types", LIST)
                .filteredOn(value -> type.equals(((Map<?, ?>) value).get("name")))
                .singleElement(MAP).extractingByKey(key, LIST)
                .extracting(value -> (String) ((Map<?, ?>) value).get("name"))
                .containsExactlyInAnyOrderElementsOf(expectedFields);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void fieldVisibilityCanDisableIntrospection() {
        GraphQL graphQL = visibilityGraphQL(NO_INTROSPECTION_FIELD_VISIBILITY);
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).anySatisfy(error -> assertThat(error)
                .isInstanceOfSatisfying(ValidationError.class,
                        validationError -> assertThat(validationError.getValidationErrorType()).isEqualTo(ValidationErrorType.FieldUndefined)));
    }

    @Test
    public void hiddenInputFieldsAreRejectedBeforeFetching() {
        AtomicInteger fetches = new AtomicInteger();
        String schema = DOCUMENTS.text("hidden-input-fields-are-rejected-before-fetching-schema");
        RuntimeWiring visible = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("hello", env -> {
            fetches.incrementAndGet();
            return "world";
        })).build();
        RuntimeWiring blocked = visible.transform(builder -> builder.fieldVisibility(
                BlockedFields.newBlock().addPattern("InputType\\.closedField").build()));
        GraphQL accepts = ContractSchema.graphQL(schema, visible);
        GraphQL rejects = ContractSchema.graphQL(schema, blocked);
        String query = DOCUMENTS.text("hidden-input-fields-are-rejected-before-fetching-query");
        ExecutionInput visibleInput = ExecutionInput.newExecutionInput(query).build();
        ExecutionInput blockedInput = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult accepted = accepts.execute(visibleInput);
        ExecutionResult rejected = rejects.execute(blockedInput);

        assertSuccessfulData(accepted, Map.of("hello", "world"));
        assertRequestError(rejected);
        assertThat(fetches).hasValue(1);
        assertThat(rejected.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.WrongType);
            assertThat(error.getMessage()).contains("contains a field not in 'InputType': 'closedField'");
        });
    }

    @Test
    public void introspectionRetainsBlockDescriptionsAndTheirLineBreaks() {
        String schema = DOCUMENTS.text("introspection-retains-block-descriptions-and-their-line-breaks-schema");
        GraphQL graphQL = ContractSchema.graphQL(schema, RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Map<String, Object> data = result.getData();
        List<?> types = (List<?>) ((Map<?, ?>) data.get("__schema")).get("types");
        assertThat(types).filteredOn(value -> "Query".equals(((Map<?, ?>) value).get("name"))).singleElement(MAP)
                .containsEntry("kind", "OBJECT")
                .containsEntry("description", "A simple GraphQL schema which is well described.\nAnd has multiple lines of description")
                .extractingByKey("fields", LIST).singleElement(MAP)
                .containsEntry("name", "translate")
                .containsEntry("description", "Translates a string from a given language into a different language.")
                .extractingByKey("args", LIST).hasSize(3)
                .filteredOn(value -> "fromLanguage".equals(((Map<?, ?>) value).get("name"))).singleElement(MAP)
                .containsEntry("description", "The original language that `text` is provided in.");
        assertThat(types).filteredOn(value -> "Language".equals(((Map<?, ?>) value).get("name"))).singleElement(MAP)
                .containsEntry("kind", "ENUM")
                .containsEntry("description", "The set of languages supported by `translate`.");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("blockedFieldPatterns")
    public void blockedFieldPatternsFilterIntrospection(String scenario, String type, List<String> patterns, String fieldList,
                                                       List<String> expectedFields) {
        GraphqlFieldVisibility blocked = BlockedFields.newBlock().addPatterns(patterns).build();
        GraphQL graphQL = visibilityGraphQL(new ScopedFieldVisibility(type, blocked));
        String query = DOCUMENTS.text("blocked-field-patterns-filter-introspection-query") + fieldList + DOCUMENTS.text("blocked-field-patterns-filter-introspection-query-2");
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(Map.of("type", type)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of(fieldList,
                expectedFields.stream().map(name -> Map.of("name", name)).toList())));
    }

    @Test
    public void executionRejectsAHiddenFieldAfterValidationIsBypassed() {
        GraphQL graphQL = visibilityGraphQL(BlockedFields.newBlock().addPattern("Droid\\.appearsIn").build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-rejects-a-hidden-field-after-validation-is-bypassed-query"))
                .root(Map.of("droid", Map.of("appearsIn", List.of("JEDI"))))
                .graphQLContext(Map.of(INTERNAL_VALIDATION_PREDICATE_HINT, (Predicate<OperationValidationRule>) rule -> false))
                .build();

        Throwable failure = graphQL.executeAsync(input).handle((result, error) -> error).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(failure).hasRootCauseInstanceOf(GraphQLException.class)
                .hasRootCauseMessage("Internal error: should never happen: Unknown field 'appearsIn' for type Droid");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("escapedStringDefaults")
    public void introspectionEscapesStringDefaults(String scenario, String value, String escaped) {
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(field -> field.name("echo").type(Scalars.GraphQLString)
                        .argument(argument -> argument.name("value").type(Scalars.GraphQLString)
                                .defaultValueProgrammatic(value)))
                .build();
        GraphQL graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).build()).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-escapes-string-defaults-query"))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("fields",
                List.of(Map.of("args", List.of(Map.of("defaultValue", "\"" + escaped + "\"")))))));
    }

    @Test
    public void operationUsesScalarResolversAndFetchersFromCombinedWiring() {
        OperationFieldWiring fallback = new OperationFieldWiring(Set.of());
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new CombinedWiringFactory(List.of(
                new NamedOperationWiring("Character"), new NamedOperationWiring("Cyborg"),
                new NamedOperationWiring("Long"), new NamedOperationWiring("cyborg"), new NamedOperationWiring("friends"), fallback)))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("operation-uses-scalar-resolvers-and-fetchers-from-combined-wiring-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-uses-scalar-resolvers-and-fetchers-from-combined-wiring-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(
                "friends", List.of(Map.of("__typename", "Droid", "name", "computed friend", "age", "42")),
                "cyborg", Map.of("__typename", "Human", "name", "computed cyborg")));
        assertThat(fallback.fallback()).contains("fetchedByDefaultDataFetcher");
    }

    @Test
    public void fieldWiringReceivesTheFieldParentAndRegistryUsedByTheOperation() {
        OperationFieldWiring factory = new OperationFieldWiring(Set.of("id", "name", "homePlanet"));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(factory).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("field-wiring-receives-the-field-parent-and-registry-used-by-the-operation-schema"), wiring);
        Map<String, Object> data = Map.of("id", "1000", "name", "Luke", "homePlanet", "Tatooine");
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-wiring-receives-the-field-parent-and-registry-used-by-the-operation-query")).root(data).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, data);
        assertThat(factory.queried()).containsExactlyInAnyOrder(
                "Human.id registered=true", "Human.name registered=true", "Human.homePlanet registered=true");
        assertThat(factory.explicit()).isEqualTo(factory.queried());
        assertThat(factory.fallback()).isEmpty();
    }

    @Test
    public void fieldsWithoutSpecificWiringUseTheFactoryFallback() {
        OperationFieldWiring factory = new OperationFieldWiring(Set.of("name"));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(factory).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("fields-without-specific-wiring-use-the-factory-fallback-schema"), wiring);
        Map<String, Object> data = Map.of("id", "1000", "name", "Luke", "homePlanet", "Tatooine");
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-wiring-receives-the-field-parent-and-registry-used-by-the-operation-query")).root(data).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, data);
        assertThat(factory.explicit()).containsExactly("Query.name registered=true");
        assertThat(factory.fallback()).containsExactly("id", "homePlanet");
        assertThat(factory.fetchedWithFallback()).containsExactlyInAnyOrder("id", "homePlanet");
    }

    private static Stream<Arguments> blockedFieldPatterns() {
        String character = "Character";
        String access = "Access";
        List<String> outputFields = List.of("appearsIn", "friends", "id", "name");
        List<String> outputWithoutName = List.of("appearsIn", "friends", "id");
        List<String> inputFields = List.of("openRoles", "questionableRoles", "secretRoles");
        List<String> inputWithoutSecret = List.of("openRoles", "questionableRoles");
        return Stream.of(
                arguments("partial field name match", character, List.of(".*\\.name"), "fields", outputWithoutName),
                arguments("no match", character, List.of("Character.mismatched"), "fields", outputFields),
                arguments("all blocked", character, List.of(".*"), "fields", List.of()),
                arguments("needs FQN to match", character, List.of("name"), "fields", outputFields),
                arguments("FQN", character, List.of("Character.name"), "fields", outputWithoutName),
                arguments("multiple patterns", character, List.of("Character.name", ".*.id"), "fields", List.of("appearsIn", "friends")),
                arguments("input partial field name match", access, List.of(".*\\.secretRoles"), "inputFields", inputWithoutSecret),
                arguments("input no match", access, List.of("Access.mismatched"), "inputFields", inputFields),
                arguments("input all blocked", access, List.of(".*"), "inputFields", List.of()),
                arguments("input needs FQN to match", access, List.of("secretRoles"), "inputFields", inputFields),
                arguments("input FQN", access, List.of("Access.secretRoles"), "inputFields", inputWithoutSecret),
                arguments("input multiple patterns", access, List.of("Access.secretRoles", ".*.questionableRoles"),
                        "inputFields", List.of("openRoles")));
    }

    private static Stream<Arguments> escapedStringDefaults() {
        return Stream.of(
                arguments("empty string", "", ""),
                arguments("plain JSON", "json", "json"),
                arguments("quotation mark", "quotation-\"", "quotation-\\\""),
                arguments("reverse solidus", "reverse-solidus-\\", "reverse-solidus-\\\\"),
                arguments("backspace", "backspace-\b", "backspace-\\b"),
                arguments("form feed", "formfeed-\f", "formfeed-\\f"),
                arguments("line feed", "newline-\n", "newline-\\n"),
                arguments("carriage return", "carriage-return-\r", "carriage-return-\\r"),
                arguments("horizontal tab", "horizontal-tab-\t", "horizontal-tab-\\t"),
                arguments("quoted JSON object", "\"{\"operator\":\"eq\", \"operands\": []}\"",
                        "\\\"{\\\"operator\\\":\\\"eq\\\", \\\"operands\\\": []}\\\""),
                arguments("plain string", "plain", "plain"),
                arguments("quotation mark and reverse solidus", "quote-\"and\\", "quote-\\\"and\\\\"),
                arguments("tab and line feed", "tab\tnewline\n", "tab\\tnewline\\n"),
                arguments("mixed escaped characters", "combo-\"\\\b\f\n\r\t", "combo-\\\"\\\\\\b\\f\\n\\r\\t"));
    }

    @Test
    public void introspectionCanReadANativeEnumArgumentDefault() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("State", type -> type.enumValues(new NaturalEnumValuesProvider<>(Thread.State.class))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("introspection-can-read-a-native-enum-argument-default-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-can-read-a-native-enum-argument-default-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__schema", Map.of("queryType", Map.of("fields", List.of(
                Map.of("args", List.of(Map.of("defaultValue", "NEW"))))))));
    }

    @Test
    public void introspectionReportsTheRelayNodeRootField() {
        GraphQL graphQL = relayGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-the-relay-node-root-field-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> node = Map.of("name", "node", "type", Map.of("name", "Node", "kind", "INTERFACE"),
                "args", List.of(Map.of("name", "id", "type",
                        Map.of("kind", "NON_NULL", "ofType", Map.of("name", "ID", "kind", "SCALAR")))));
        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData())
                .extractingByKey("__schema", MAP)
                .extractingByKey("queryType", MAP)
                .extractingByKey("fields", LIST).first().isEqualTo(node);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("relayTypes")
    public void introspectionReportsRelayConnectionAndEdgeFields(String type, List<Map<String, Object>> fieldTypes) {
        GraphQL graphQL = relayGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-relay-connection-and-edge-fields-query")).variables(Map.of("type", type)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("fields", fieldTypes)));
    }

    private static Stream<Arguments> relayTypes() {
        Map<String, Object> nodeType = new LinkedHashMap<>(Map.of("name", "Stuff", "kind", "OBJECT"));
        nodeType.put("ofType", null);
        return Stream.of(
                arguments("StuffConnection", List.of(
                        Map.of("name", "edges", "type", wrappedRelayType("LIST", "StuffEdge", "OBJECT")),
                        Map.of("name", "pageInfo", "type", wrappedRelayType("NON_NULL", "PageInfo", "OBJECT")))),
                arguments("StuffEdge", List.of(
                        Map.of("name", "node", "type", nodeType),
                        Map.of("name", "cursor", "type", wrappedRelayType("NON_NULL", "String", "SCALAR")))));
    }

    private static Map<String, Object> wrappedRelayType(String kind, String type, String innerKind) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", null);
        info.put("kind", kind);
        info.put("ofType", Map.of("name", type, "kind", innerKind));
        return info;
    }

    private static GraphQL relayGraphQL() {
        Relay relay = new Relay();
        GraphQLObjectType stuff = GraphQLObjectType.newObject().name("Stuff")
                .field(field -> field.name("id").type(Scalars.GraphQLString)).build();
        GraphQLInterfaceType node = relay.nodeInterface(environment -> null);
        GraphQLObjectType edge = relay.edgeType("Stuff", stuff, node, List.of());
        GraphQLObjectType connection = relay.connectionType("Stuff", edge, List.of());
        GraphQLObjectType query = GraphQLObjectType.newObject().name("RelayQuery")
                .field(relay.nodeField(node, environment -> null))
                .field(field -> field.name("stuffs").type(connection)).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).additionalType(Relay.pageInfoType).build()).build();
    }

    private static Stream<Arguments> visibilityCases() {
        return Stream.of(
                arguments("Character", List.of(), "fields", List.of("appearsIn", "friends", "id", "name")),
                arguments("Character", List.of("Character\\.name"), "fields", List.of("appearsIn", "friends", "id")),
                arguments("Droid", List.of(), "fields", List.of("appearsIn", "friends", "id", "name", "primaryFunction")),
                arguments("Droid", List.of("Droid\\.name", "Droid\\.appearsIn"), "fields", List.of("friends", "id", "primaryFunction")),
                arguments("InputType", List.of(), "inputFields", List.of("openField", "closedField")),
                arguments("InputType", List.of("InputType\\.closedField"), "inputFields", List.of("openField")));
    }

    private static GraphQL visibilityGraphQL(GraphqlFieldVisibility visibility) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().fieldVisibility(visibility)
                .type("Character", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Droid")))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("visibility-graph-ql-schema"), wiring);
    }

    private static GraphQL introspectionGraphQL() {
        String sdl = DOCUMENTS.text("introspection-graph-ql-schema");
        GraphQLScalarType url = GraphQLScalarType.newScalar().name("URL")
                .coercing(Scalars.GraphQLString.getCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(url).build();
        return ContractSchema.graphQL(sdl, wiring);
    }
}

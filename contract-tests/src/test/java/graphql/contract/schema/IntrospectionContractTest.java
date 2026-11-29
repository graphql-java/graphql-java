package graphql.contract.schema;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.DefaultValueCoercing;
import graphql.contract.helper.EmployeeReferenceCoercing;
import graphql.contract.helper.IntrospectionInputDefault;
import graphql.contract.helper.LegacyInputDefault;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.introspection.Introspection;
import graphql.introspection.IntrospectionDisabledError;
import graphql.introspection.IntrospectionQueryBuilder;
import graphql.introspection.IntrospectionResultToSchema;
import graphql.introspection.IntrospectionWithDirectivesSupport;
import graphql.language.Document;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.language.AstPrinter.printAst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class IntrospectionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/introspection-documents.yaml");
    private static final String STANDARD_INTROSPECTION_QUERY = DOCUMENTS.text("standard-introspection-query");

    private static final String QUERY_SCHEMA = DOCUMENTS.text("query-schema");
    private static final String DEPRECATION_SCHEMA = DOCUMENTS.text("deprecation-schema");

    @Test
    public void standardIntrospectionExpandsWrappedTypesToTheScalar() {
        GraphQL graphQL = graphQL(DOCUMENTS.text("standard-introspection-expands-wrapped-types-to-the-scalar-schema"));
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> type = object(named(members(schema(result), "types"), "GeoPolygon"), "fields", "coordinates", "type");
        assertThat(typeChain(type)).containsExactly("NON_NULL", "LIST", "LIST", "LIST", "LIST", "LIST", "SCALAR Float");
        assertThat(typeAtDepth(type, 6)).containsEntry("ofType", null);
    }

    @Test
    public void introspectionReturnsTheSchemaDescription() {
        GraphQL graphQL = graphQL(DOCUMENTS.text("introspection-returns-the-schema-description-schema"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-returns-the-schema-description-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__schema", Map.of("description", "This is my schema")));
    }

    @Test
    public void standardIntrospectionReportsRepeatableDirectives() {
        GraphQL graphQL = graphQL(DOCUMENTS.text("standard-introspection-reports-repeatable-directives-schema") + QUERY_SCHEMA);
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(named(members(schema(result), "directives"), "repeatableDirective")).containsEntry("isRepeatable", true);
    }

    @Test
    public void introspectionReportsDeprecationOnFieldsValuesAndArguments() {
        GraphQL graphQL = graphQL(DEPRECATION_SCHEMA);
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> introspection = schema(result);
        List<Map<String, Object>> types = members(introspection, "types");
        List<Map<String, Object>> fields = members(named(types, "Query"), "fields");
        Map<String, Object> namedField = named(fields, "namedField");
        Map<String, Object> notDeprecated = named(fields, "notDeprecated");
        assertDeprecated(namedField);
        assertCurrent(notDeprecated);
        assertDeprecated(named(members(named(types, "Color"), "enumValues"), "RED"));
        assertDeprecated(named(members(named(types, "InputType"), "inputFields"), "inputField"));
        assertDeprecated(named(members(namedField, "args"), "arg"));
        assertCurrent(named(members(notDeprecated, "args"), "arg"));
        List<Map<String, Object>> directiveArguments = members(named(members(introspection, "directives"), "someDirective"), "args");
        assertThat(directiveArguments).extracting(argument -> argument.get("name"))
                .containsExactlyInAnyOrder("deprecatedArg", "notDeprecatedArg");
        assertDeprecated(named(directiveArguments, "deprecatedArg"));
    }

    @Test
    public void introspectionCanFilterDeprecatedFieldsValuesAndArguments() {
        GraphQL graphQL = graphQL(DEPRECATION_SCHEMA);
        ExecutionInput filtered = ExecutionInput.newExecutionInput(
                STANDARD_INTROSPECTION_QUERY.replace("includeDeprecated: true", "includeDeprecated: false")).build();
        ExecutionInput unfiltered = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult current = graphQL.execute(filtered);
        ExecutionResult all = graphQL.execute(unfiltered);

        List<Map<String, Object>> currentTypes = members(schema(current), "types");
        List<Map<String, Object>> allTypes = members(schema(all), "types");
        List<Map<String, Object>> currentFields = members(named(currentTypes, "Query"), "fields");
        List<Map<String, Object>> allFields = members(named(allTypes, "Query"), "fields");
        assertThat(currentFields).extracting(field -> field.get("name")).containsExactly("notDeprecated");
        assertThat(allFields).extracting(field -> field.get("name")).containsExactly("namedField", "notDeprecated");
        assertThat(members(named(currentFields, "notDeprecated"), "args")).extracting(argument -> argument.get("name"))
                .containsExactly("arg");
        assertThat(members(named(allFields, "notDeprecated"), "args")).hasSize(2);
        assertThat(members(named(currentTypes, "Color"), "enumValues")).extracting(value -> value.get("name")).containsExactly("BLUE");
        assertThat(members(named(allTypes, "Color"), "enumValues")).hasSize(2);
        assertThat(members(named(currentTypes, "InputType"), "inputFields")).extracting(field -> field.get("name"))
                .containsExactly("notDeprecatedInputField");
        assertThat(members(named(allTypes, "InputType"), "inputFields")).hasSize(2);
    }

    @Test
    public void includeDeprecatedIsANonNullBooleanDefaultingToFalse() {
        GraphQL graphQL = graphQL(QUERY_SCHEMA);
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        List<Map<String, Object>> types = members(schema(result), "types");
        List<Map<String, Object>> typeFields = members(named(types, "__Type"), "fields");
        assertIncludeDeprecatedArgument(named(typeFields, "fields"));
        assertIncludeDeprecatedArgument(named(typeFields, "enumValues"));
        assertIncludeDeprecatedArgument(named(typeFields, "inputFields"));
        assertIncludeDeprecatedArgument(named(members(named(types, "__Field"), "fields"), "args"));
        assertIncludeDeprecatedArgument(named(members(named(types, "__Directive"), "fields"), "args"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullDeprecationSelections")
    public void includeDeprecatedRejectsExplicitNull(String field, String query) {
        GraphQL graphQL = graphQL(QUERY_SCHEMA);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .satisfies(error -> assertThat(error.getMessage()).contains("includeDeprecated", "must not be null"));
    }

    @Test
    public void customIntrospectionFetcherCanFilterTypeFields() {
        GraphQL original = graphQL(DOCUMENTS.text("custom-introspection-fetcher-can-filter-type-fields-schema"));
        GraphQLSchema schema = original.getGraphQLSchema();
        DataFetcher<?> visibleFields = environment -> {
            if (environment.getSource() instanceof GraphQLFieldsContainer type) {
                return type.getFieldDefinitions().stream().filter(field -> field.getName().startsWith("in")).toList();
            }
            return null;
        };
        GraphQLCodeRegistry registry = schema.getCodeRegistry().transform(builder ->
                builder.dataFetcher(FieldCoordinates.coordinates("__Type", "fields"), visibleFields));
        GraphQL custom = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(registry))).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("custom-introspection-fetcher-can-filter-type-fields-query")).build();

        ExecutionResult full = original.execute(input);
        ExecutionResult filtered = custom.execute(input);

        assertSuccessfulData(full, Map.of("__type", Map.of("fields", fieldNames("inA", "inB", "inC", "outA", "outB", "outC"))));
        assertSuccessfulData(filtered, Map.of("__type", Map.of("fields", fieldNames("inA", "inB", "inC"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("programmaticDefaults")
    @SuppressWarnings("deprecation")
    public void introspectionPrintsProgrammaticInputObjectDefaults(String kind, Object defaultValue, String expected) {
        GraphQLInputObjectType objectType = GraphQLInputObjectType.newInputObject().name("InputObjectType")
                .field(GraphQLInputObjectField.newInputObjectField().name("inputField").type(Scalars.GraphQLString))
                .build();
        GraphQLArgument.Builder argument = GraphQLArgument.newArgument().name("argument").type(objectType);
        GraphQLArgument defaultedArgument = kind.equals("map") ? argument.defaultValueProgrammatic(defaultValue).build()
                : argument.defaultValue(defaultValue).build();
        GraphQL graphQL = graphQLWithArgument(defaultedArgument);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-prints-programmatic-input-object-defaults-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("fields", List.of(Map.of("args", List.of(Map.of("defaultValue", expected)))))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("legacyInputDefaults")
    public void introspectionRendersTheLegacyDefaultValues(
            String scenario, List<GraphQLArgument> defaults, Map<String, String> expected) {
        GraphQL graphQL = graphQLWithArguments(defaults);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-renders-the-legacy-default-values-query")).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(introspectedArgumentDefaults(result)).containsExactlyInAnyOrderEntriesOf(expected);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void introspectionUsesTheCoercionMethodForEachDefaultValueRepresentation() {
        DefaultValueCoercing coercing = new DefaultValueCoercing();
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("DateTime").coercing(coercing).build();
        String external = "2022-05-16T19:52:37Z";
        ZonedDateTime internal = ZonedDateTime.parse("2023-01-01T00:00:00Z");
        GraphQLArgument externalDefault = GraphQLArgument.newArgument().name("external").type(scalar)
                .defaultValueProgrammatic(external).build();
        GraphQLArgument internalDefault = legacyArgument("internal", scalar, internal);
        GraphQL graphQL = graphQLWithArguments(List.of(externalDefault, internalDefault));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-renders-the-legacy-default-values-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(introspectedArgumentDefaults(result)).containsExactlyInAnyOrderEntriesOf(
                Map.of("external", "\"2022-05-16T19:52:37Z\"", "internal", "\"2023-01-01T00:00Z\""));
        assertThat(coercing.getLiteralInputs()).containsExactly(external);
        assertThat(coercing.getSerializeInputs()).containsExactly(internal);
    }

    private static Map<String, String> introspectedArgumentDefaults(ExecutionResult result) {
        assertSuccessfulResult(result);
        Map<String, Map<String, Object>> data = result.getData();
        Map<String, Object> field = members(data.get("__type"), "fields").get(0);
        return members(field, "args").stream().collect(Collectors.toMap(
                argument -> (String) argument.get("name"), argument -> (String) argument.get("defaultValue")));
    }

    @SuppressWarnings("deprecation")
    private static GraphQLArgument legacyArgument(String name, GraphQLInputType type, Object value) {
        return GraphQLArgument.newArgument().name(name).type(type).defaultValue(value).build();
    }

    private static Stream<Arguments> legacyInputDefaults() {
        Map<String, String> nativeEnumValue = Map.of("arbitrary", "value");
        GraphQLEnumType enumeration = GraphQLEnumType.newEnum().name("MyEnum")
                .value("HELLO").value("GOODBYE").value("COMPLEX", nativeEnumValue).build();
        GraphQLInputObjectType object = GraphQLInputObjectType.newInputObject().name("MyInputObj")
                .field(field -> field.name("foo").type(Scalars.GraphQLFloat))
                .field(field -> field.name("bar").type(enumeration)).build();
        GraphQLList strings = GraphQLList.list(Scalars.GraphQLString);
        return Stream.concat(legacyScalarDefaults(), Stream.of(
                arguments("enum", List.of(
                        legacyArgument("name", enumeration, "HELLO"), legacyArgument("nativeValue", enumeration, nativeEnumValue)),
                        Map.of("name", "HELLO", "nativeValue", "COMPLEX")),
                arguments("array-shaped lists", List.of(
                        legacyArgument("strings", strings, List.of("FOO", "BAR")),
                        legacyArgument("enums", GraphQLList.list(enumeration), List.of("HELLO", "GOODBYE"))),
                        Map.of("strings", "[\"FOO\", \"BAR\"]", "enums", "[HELLO, GOODBYE]")),
                arguments("list singleton", List.of(legacyArgument("single", strings, "FOO")), Map.of("single", "\"FOO\"")),
                arguments("list", List.of(legacyArgument("values", strings, List.of("hello", "world"))),
                        Map.of("values", "[\"hello\", \"world\"]")),
                arguments("Java array", List.of(legacyArgument("values", strings, new String[]{"hello", "world"})),
                        Map.of("values", "[\"hello\", \"world\"]")),
                arguments("input object", List.of(legacyArgument("map", object, Map.of("foo", 3, "bar", "HELLO")),
                                legacyArgument("bean", object, new LegacyInputDefault())),
                        Map.of("map", DOCUMENTS.text("legacy-input-defaults-query"), "bean", DOCUMENTS.text("legacy-input-defaults-query")))));
    }

    private static Stream<Arguments> legacyScalarDefaults() {
        return Stream.of(
                arguments("Boolean", List.of(
                        legacyArgument("enabled", Scalars.GraphQLBoolean, true),
                        legacyArgument("disabled", Scalars.GraphQLBoolean, false),
                        legacyArgument("zero", Scalars.GraphQLBoolean, 0),
                        legacyArgument("one", Scalars.GraphQLBoolean, 1),
                        legacyArgument("required", GraphQLNonNull.nonNull(Scalars.GraphQLBoolean), 0),
                        legacyArgument("explicitNull", Scalars.GraphQLBoolean, null)),
                        Map.of("enabled", "true", "disabled", "false", "zero", "false", "one", "true",
                                "required", "false", "explicitNull", "null")),
                arguments("Int", List.of(legacyArgument("decimal", Scalars.GraphQLInt, new BigDecimal("123.0")),
                        legacyArgument("exponent", Scalars.GraphQLInt, new BigDecimal("1e4"))),
                        Map.of("decimal", "123", "exponent", "10000")),
                arguments("Float", List.of(legacyArgument("whole", Scalars.GraphQLFloat, 123.0),
                        legacyArgument("fraction", Scalars.GraphQLFloat, 123.5),
                        legacyArgument("smallExponent", Scalars.GraphQLFloat, 1e4),
                        legacyArgument("largeExponent", Scalars.GraphQLFloat, 1e40)),
                        Map.of("whole", "123.0", "fraction", "123.5", "smallExponent", "10000.0", "largeExponent", "1.0E+40")),
                arguments("String", List.of(
                        legacyArgument("word", Scalars.GraphQLString, "hello"),
                        legacyArgument("escaped", Scalars.GraphQLString, "VA\n\t\f\r\b\\LUE"),
                        legacyArgument("quoted", Scalars.GraphQLString, "VA\\L\"UE"),
                        legacyArgument("number", Scalars.GraphQLString, 123),
                        legacyArgument("bool", Scalars.GraphQLString, false),
                        legacyArgument("explicitNull", Scalars.GraphQLString, null)),
                        Map.of("word", "\"hello\"", "escaped", "\"VA\\n\\t\\f\\r\\b\\\\LUE\"", "quoted", "\"VA\\\\L\\\"UE\"",
                                "number", "\"123\"", "bool", "\"false\"", "explicitNull", "null")),
                arguments("ID", List.of(legacyArgument("word", Scalars.GraphQLID, "hello"),
                        legacyArgument("line", Scalars.GraphQLID, "VA\nLUE"),
                        legacyArgument("number", Scalars.GraphQLID, 123),
                        legacyArgument("explicitNull", Scalars.GraphQLID, null)),
                        Map.of("word", "\"hello\"", "line", "\"VA\\nLUE\"", "number", "123", "explicitNull", "null")));
    }

    @Test
    public void generatedIntrospectionQueryCanControlWhichMetadataIsReturned() {
        String sdl = DOCUMENTS.text("generated-introspection-query-can-control-which-metadata-is-returned-schema");
        GraphQLScalarType uuid = GraphQLScalarType.newScalar().name("UUID").coercing(Scalars.GraphQLString.getCoercing()).build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, RuntimeWiring.newRuntimeWiring().scalar(uuid).build());
        ExecutionInput minimal = ExecutionInput.newExecutionInput(introspectionQuery(false, 5)).build();
        ExecutionInput complete = ExecutionInput.newExecutionInput(introspectionQuery(true, 7)).build();

        ExecutionResult withoutMetadata = graphQL.execute(minimal);
        ExecutionResult withMetadata = graphQL.execute(complete);

        assertIntrospectionOptions(schema(withoutMetadata), false, 5);
        assertIntrospectionOptions(schema(withMetadata), true, 7);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void introspectionPrintsALegacyNullDefaultAsALiteral() {
        GraphQLArgument argument = GraphQLArgument.newArgument().name("arg").type(Scalars.GraphQLString)
                .defaultValue(null).build();
        GraphQL graphQL = graphQLWithArgument(argument);
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> field = named(members(named(members(schema(result), "types"), "Query"), "fields"), "field");
        assertThat(named(members(field, "args"), "arg")).containsEntry("defaultValue", "null");
    }

    @Test
    public void introspectionDistinguishesOneOfRegularInputAndOutputTypes() {
        GraphQL graphQL = graphQL(DOCUMENTS.text("introspection-distinguishes-one-of-regular-input-and-output-types-schema"));
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        List<Map<String, Object>> types = members(schema(result), "types");
        assertThat(named(types, "Regular")).containsEntry("isOneOf", false);
        assertThat(named(types, "Choice")).containsEntry("isOneOf", true);
        assertThat(named(types, "Query")).containsEntry("isOneOf", null);
    }

    @ParameterizedTest(name = "serial strategy={0}")
    @ValueSource(booleans = {false, true})
    public void jvmIntrospectionSwitchAppliesToBothQueryStrategies(boolean serialStrategy) {
        GraphQL.Builder builder = ContractSchema.graphQLBuilder(QUERY_SCHEMA, RuntimeWiring.newRuntimeWiring().build());
        GraphQL graphQL = serialStrategy ? builder.queryExecutionStrategy(new AsyncSerialExecutionStrategy()).build() : builder.build();
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();
        boolean original = Introspection.isEnabledJvmWide();

        try {
            Introspection.enabledJvmWide(true);
            ExecutionResult initial = graphQL.execute(input);
            Introspection.enabledJvmWide(false);
            ExecutionResult disabled = graphQL.execute(input);
            Introspection.enabledJvmWide(true);
            ExecutionResult restored = graphQL.execute(input);

            assertSuccessfulResult(initial);
            assertIntrospectionDisabled(disabled);
            assertSuccessfulResult(restored);
        } finally {
            Introspection.enabledJvmWide(original);
        }
    }

    @Test
    public void requestContextCanDisableIntrospection() {
        GraphQL graphQL = graphQL(QUERY_SCHEMA);
        String query = STANDARD_INTROSPECTION_QUERY;
        ExecutionInput normal = ExecutionInput.newExecutionInput(query).build();
        ExecutionInput enabled = ExecutionInput.newExecutionInput(query)
                .graphQLContext(Map.of(Introspection.INTROSPECTION_DISABLED, false)).build();
        ExecutionInput disabled = ExecutionInput.newExecutionInput(query)
                .graphQLContext(Map.of(Introspection.INTROSPECTION_DISABLED, true)).build();

        ExecutionResult ordinaryResult = graphQL.execute(normal);
        ExecutionResult enabledResult = graphQL.execute(enabled);
        ExecutionResult disabledResult = graphQL.execute(disabled);

        assertSuccessfulResult(ordinaryResult);
        assertSuccessfulResult(enabledResult);
        assertIntrospectionDisabled(disabledResult);
    }

    @Test
    public void disabledRootIntrospectionStopsBeforeFetchingOtherFields() {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("normalField", environment -> {
            fetches.incrementAndGet();
            return "normal";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("disabled-root-introspection-stops-before-fetching-other-fields-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("disabled-root-introspection-stops-before-fetching-other-fields-query")).build();
        boolean original = Introspection.isEnabledJvmWide();

        try {
            Introspection.enabledJvmWide(true);
            ExecutionResult initial = graphQL.execute(input);
            Introspection.enabledJvmWide(false);
            ExecutionResult disabled = graphQL.execute(input);

            assertSuccessfulResult(initial);
            assertIntrospectionDisabled(disabled);
            assertThat((Object) disabled.getData()).isNull();
            assertThat(fetches).hasValue(1);
        } finally {
            Introspection.enabledJvmWide(original);
        }
    }

    @Test
    public void disabledIntrospectionAppliesToQueryTypesReachedThroughNestedFields() {
        GraphQL graphQL = graphQL(DOCUMENTS.text("disabled-introspection-applies-to-query-types-reached-through-nested-fields-schema"));
        Map<String, Object> root = Map.of("viewer", Map.of(), "doIt", Map.of("query", Map.of()));
        ExecutionInput nestedSchema = ExecutionInput.newExecutionInput(DOCUMENTS.text("disabled-introspection-applies-to-query-types-reached-through-nested-fields-query")).root(root).build();
        ExecutionInput nestedType = ExecutionInput.newExecutionInput(DOCUMENTS.text("disabled-introspection-applies-to-query-types-reached-through-nested-fields-query-2")).root(root).build();
        ExecutionInput nestedMutation = ExecutionInput.newExecutionInput(DOCUMENTS.text("disabled-introspection-applies-to-query-types-reached-through-nested-fields-query-3"))
                .root(root).graphQLContext(Map.of(Introspection.INTROSPECTION_DISABLED, true)).build();
        boolean original = Introspection.isEnabledJvmWide();

        try {
            Introspection.enabledJvmWide(true);
            ExecutionResult initial = graphQL.execute(nestedSchema);
            Introspection.enabledJvmWide(false);
            ExecutionResult disabledSchema = graphQL.execute(nestedSchema);
            ExecutionResult disabledType = graphQL.execute(nestedType);
            Introspection.enabledJvmWide(true);
            ExecutionResult disabledMutation = graphQL.execute(nestedMutation);

            assertSuccessfulData(initial, Map.of("viewer", Map.of("__schema", Map.of("queryType", Map.of("name", "Query")))));
            assertIntrospectionDisabled(disabledSchema);
            assertThat((Object) disabledSchema.getData()).isEqualTo(Collections.singletonMap("viewer", null));
            assertIntrospectionDisabled(disabledType);
            assertThat((Object) disabledType.getData()).isEqualTo(Map.of("viewer", Collections.singletonMap("__type", null)));
            assertIntrospectionDisabled(disabledMutation);
            assertThat((Object) disabledMutation.getData()).isEqualTo(Map.of("doIt", Collections.singletonMap("query", null)));
        } finally {
            Introspection.enabledJvmWide(original);
        }
    }

    @Test
    public void oneOfInputStillRejectsMultipleKeysAfterIntrospectionRoundTrip() {
        GraphQL original = graphQL(DOCUMENTS.text("one-of-input-still-rejects-multiple-keys-after-introspection-round-trip-schema"));
        ExecutionInput metadata = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();
        ExecutionInput invalid = ExecutionInput.newExecutionInput(DOCUMENTS.text("one-of-input-still-rejects-multiple-keys-after-introspection-round-trip-query")).build();

        ExecutionResult introspection = original.execute(metadata);
        GraphQL rebuilt = graphQL(printAst(schemaDocument(introspection)));
        ExecutionResult result = rebuilt.execute(invalid);

        assertThat(rebuilt.getGraphQLSchema().getType("UserLookup")).isInstanceOfSatisfying(GraphQLInputObjectType.class,
                input -> assertThat(input.isOneOf()).isTrue());
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error ->
                assertThat(error.getMessage()).contains("Exactly one key must be specified for OneOf type 'UserLookup'"));
    }

    @Test
    public void standardIntrospectionCanRebuildTheQuerySchema() {
        GraphQL original = graphQL(DOCUMENTS.text("standard-introspection-can-rebuild-the-query-schema-schema"));
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult initial = original.execute(input);
        GraphQL rebuilt = graphQL(printAst(schemaDocument(initial)));
        ExecutionResult roundTrip = rebuilt.execute(input);

        assertSuccessfulResult(roundTrip);
        assertThat((Object) roundTrip.getData()).isEqualTo((Object) initial.getData());
    }

    @Test
    public void introspectionRoundTripPreservesComplexArgumentDefaults() {
        GraphQL original = graphQL(DOCUMENTS.text("introspection-round-trip-preserves-complex-argument-defaults-schema"));
        ExecutionInput input = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();

        ExecutionResult initial = original.execute(input);
        GraphQL rebuilt = graphQL(printAst(schemaDocument(initial)));
        ExecutionResult roundTrip = rebuilt.execute(input);

        List<Map<String, Object>> types = members(schema(roundTrip), "types");
        Map<String, Object> outputField = named(members(named(types, "Query"), "fields"), "outputField");
        List<Map<String, Object>> arguments = members(outputField, "args");
        assertThat(named(arguments, "inputArg")).containsEntry("defaultValue", DOCUMENTS.text("introspection-round-trip-preserves-complex-argument-defaults-query"));
        assertThat(named(arguments, "inputBoolean")).containsEntry("defaultValue", "true");
        assertThat(named(arguments, "inputInt")).containsEntry("defaultValue", "1");
        assertThat(named(arguments, "inputString")).containsEntry("defaultValue", "\"viaArgString\"");
        List<Map<String, Object>> fields = members(named(types, "InputType"), "inputFields");
        assertThat(named(fields, "age")).containsEntry("defaultValue", "-1");
        assertThat(named(fields, "name")).containsEntry("defaultValue", "\"defaultName\"");
        assertThat(named(fields, "rocks")).containsEntry("defaultValue", "true");
        assertThat(named(fields, "complex")).containsEntry("defaultValue", DOCUMENTS.text("introspection-round-trip-preserves-complex-argument-defaults-query-2"));
    }

    @Test
    public void introspectionReportsAppliedDirectivesAndTheirDefaults() {
        GraphQL graphQL = withDirectives(DOCUMENTS.text("introspection-reports-applied-directives-and-their-defaults-schema"), new IntrospectionWithDirectivesSupport());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-applied-directives-and-their-defaults-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> metadata = schema(result);
        assertThat(members(metadata, "directives")).extracting(value -> value.get("name")).containsExactly(
                "include", "skip", "defer", "experimental_disableErrorPropagation", "example", "secret", "noDefault",
                "deprecated", "specifiedBy", "oneOf");
        assertThat(members(metadata, "appliedDirectives")).containsExactly(applied("example", "argName", "\"onSchema\""));
        List<Map<String, Object>> types = members(metadata, "types");
        Map<String, Object> hello = named(types, "Hello");
        assertThat(members(named(types, "Query"), "appliedDirectives")).containsExactly(
                applied("example", "argName", "\"onQuery\""), applied("noDefault", "arg1", "\"set\""));
        assertThat(members(hello, "appliedDirectives")).containsExactly(
                applied("example", "argName", "\"default\""), Map.of("name", "noDefault", "args", List.of()));
        assertThat(members(named(members(hello, "fields"), "world"), "appliedDirectives"))
                .containsExactly(applied("deprecated", "reason", "\"No longer supported\""));
        Map<String, Object> inputField = named(members(named(types, "InputType"), "inputFields"), "inputField");
        assertThat(members(inputField, "appliedDirectives")).containsExactly(applied("example", "argName", "\"onInputField\""));
    }

    @Test
    public void introspectionFiltersDirectiveDefinitionsAndApplicationsWithTheSamePredicate() {
        GraphQL graphQL = withDirectives(DOCUMENTS.text("introspection-filters-directive-definitions-and-applications-with-the-same-predicate-schema"), new IntrospectionWithDirectivesSupport(environment -> !environment.getDirectiveName().contains("secret")));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-filters-directive-definitions-and-applications-with-the-same-predicate-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> metadata = schema(result);
        assertThat(members(metadata, "directives")).extracting(value -> value.get("name")).containsExactly(
                "include", "skip", "defer", "experimental_disableErrorPropagation", "example", "deprecated", "specifiedBy", "oneOf");
        assertThat(members(named(members(metadata, "types"), "Hello"), "appliedDirectives"))
                .containsExactly(applied("example", "argName", "\"default\""));
    }

    @Test
    public void introspectionReportsDirectivesAttachedToDirectiveDefinitions() {
        GraphQL graphQL = withDirectives(DOCUMENTS.text("introspection-reports-directives-attached-to-directive-definitions-schema"), new IntrospectionWithDirectivesSupport());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-directives-attached-to-directive-definitions-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> metadata = schema(result);
        assertThat(members(metadata, "defaultDirectives")).extracting(value -> value.get("name")).contains("target").doesNotContain("old");
        List<Map<String, Object>> allDirectives = members(metadata, "allDirectives");
        assertThat(allDirectives).extracting(value -> value.get("name")).contains("old");
        assertThat(members(named(allDirectives, "target"), "appliedDirectives"))
                .containsExactly(applied("meta", "argName", "\"onDirective\""));
    }

    @ParameterizedTest(name = "prefix={0}")
    @ValueSource(strings = {"__x__", "__"})
    public void introspectionUsesTheConfiguredAppliedDirectiveTypePrefix(String prefix) {
        GraphQL graphQL = withDirectives(QUERY_SCHEMA, new IntrospectionWithDirectivesSupport(environment -> true, prefix));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-uses-the-configured-applied-directive-type-prefix-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(members(schema(result), "types")).extracting(value -> value.get("name"))
                .contains(prefix + "AppliedDirective", prefix + "DirectiveArgument");
    }

    @Test
    public void introspectionAdvertisesEachDirectiveLocationOnceWithItsEnumName() {
        GraphQL graphQL = graphQL(QUERY_SCHEMA);
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("introspection-advertises-each-directive-location-once-with-its-enum-name-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        Map<String, Object> type = object(result.getData(), "__type");
        List<String> actual = members(type, "enumValues").stream().map(value -> (String) value.get("name")).toList();
        List<String> expected = Stream.of(Introspection.DirectiveLocation.values()).map(Enum::name).toList();
        assertThat(actual).hasSize(20).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
        for (String name : actual) {
            assertThat(Introspection.__DirectiveLocation.getValue(name).getValue()).isEqualTo(Introspection.DirectiveLocation.valueOf(name));
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"SDL", "programmatic"})
    public void introspectionRoundTripPreservesComplexCustomScalarDefaults(String placement) {
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("EmployeeRef").coercing(new EmployeeReferenceCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar).build();
        GraphQL original = placement.equals("SDL")
                ? ContractSchema.graphQL(DOCUMENTS.text("introspection-round-trip-preserves-complex-custom-scalar-defaults-schema"), wiring)
                : graphQLWithArgument(GraphQLArgument.newArgument().name("arg").type(scalar)
                        .defaultValueProgrammatic(List.of("123", BigInteger.valueOf(5))).build());
        String expected = placement.equals("SDL") ? DOCUMENTS.text("introspection-round-trip-preserves-complex-custom-scalar-defaults-query") : DOCUMENTS.text("introspection-round-trip-preserves-complex-custom-scalar-defaults-query-2");
        ExecutionInput schemaRequest = ExecutionInput.newExecutionInput(STANDARD_INTROSPECTION_QUERY).build();
        ExecutionInput argumentRequest = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("introspection-prints-programmatic-input-object-defaults-query")).build();

        ExecutionResult initial = original.execute(schemaRequest);
        GraphQL rebuilt = ContractSchema.graphQL(printAst(schemaDocument(initial)), wiring);
        ExecutionResult roundTrip = rebuilt.execute(argumentRequest);

        Map<String, Object> defaultValue = Map.of("defaultValue", expected);
        assertSuccessfulData(roundTrip, Map.of("__type", Map.of("fields", List.of(Map.of("args", List.of(defaultValue))))));
        List<Map<String, Object>> initialTypes = members(schema(initial), "types");
        Map<String, Object> initialField = named(members(named(initialTypes, "Query"), "fields"), "field");
        assertThat(named(members(initialField, "args"), "arg")).containsEntry("defaultValue", expected);
    }

    private static Stream<Arguments> nullDeprecationSelections() {
        return Stream.of(
                arguments("__Type.fields", DOCUMENTS.text("null-deprecation-selections-query")),
                arguments("__Type.enumValues", DOCUMENTS.text("null-deprecation-selections-query-2")),
                arguments("__Type.inputFields", DOCUMENTS.text("null-deprecation-selections-query-3")),
                arguments("__Field.args", DOCUMENTS.text("null-deprecation-selections-query-4")),
                arguments("__Directive.args", DOCUMENTS.text("null-deprecation-selections-query-5")));
    }

    private static Stream<Arguments> programmaticDefaults() {
        return Stream.of(
                arguments("map", Map.of("inputField", "value1"), DOCUMENTS.text("programmatic-defaults-query")),
                arguments("object", new IntrospectionInputDefault(), DOCUMENTS.text("programmatic-defaults-query-2")));
    }

    private static GraphQL graphQL(String sdl) {
        return ContractSchema.graphQL(sdl, RuntimeWiring.newRuntimeWiring().build());
    }

    private static GraphQL graphQLWithArgument(GraphQLArgument argument) {
        return graphQLWithArguments(List.of(argument));
    }

    private static GraphQL graphQLWithArguments(List<GraphQLArgument> arguments) {
        GraphQLFieldDefinition field = GraphQLFieldDefinition.newFieldDefinition().name("field")
                .type(Scalars.GraphQLString).arguments(arguments).build();
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query").field(field).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).build()).build();
    }

    private static GraphQL withDirectives(String sdl, IntrospectionWithDirectivesSupport support) {
        return GraphQL.newGraphQL(support.apply(graphQL(sdl).getGraphQLSchema())).build();
    }

    private static String introspectionQuery(boolean enabled, int depth) {
        return IntrospectionQueryBuilder.build(IntrospectionQueryBuilder.Options.defaultOptions()
                .descriptions(enabled).specifiedByUrl(enabled).directiveIsRepeatable(enabled)
                .schemaDescription(enabled).inputValueDeprecation(enabled).typeRefFragmentDepth(depth));
    }

    private static void assertIntrospectionOptions(Map<String, Object> metadata, boolean enabled, int depth) {
        List<Map<String, Object>> types = members(metadata, "types");
        List<Map<String, Object>> fields = members(named(types, "Query"), "fields");
        assertThat(metadata.containsKey("description")).isEqualTo(enabled);
        assertThat(named(fields, "current").containsKey("description")).isEqualTo(enabled);
        assertThat(named(types, "UUID").containsKey("specifiedByURL")).isEqualTo(enabled);
        assertThat(named(members(metadata, "directives"), "repeatableDirective").containsKey("isRepeatable")).isEqualTo(enabled);
        assertThat(members(named(types, "InputType"), "inputFields").stream().anyMatch(field -> field.get("name").equals("inputField")))
                .isEqualTo(enabled);
        assertThat(typeAtDepth(object(named(fields, "tenDimensionalList"), "type"), depth)).doesNotContainKey("ofType");
    }

    private static List<String> typeChain(Map<String, Object> type) {
        java.util.ArrayList<String> chain = new ArrayList<>();
        Map<String, Object> current = type;
        while (current != null) {
            String kind = (String) current.get("kind");
            Object name = current.get("name");
            chain.add(name == null ? kind : kind + " " + name);
            current = object(current, "ofType");
        }
        return chain;
    }

    private static Map<String, Object> typeAtDepth(Map<String, Object> initial, int depth) {
        Map<String, Object> type = initial;
        for (int level = 0; level < depth; level++) {
            type = object(type, "ofType");
        }
        return type;
    }

    private static Document schemaDocument(ExecutionResult result) {
        assertSuccessfulResult(result);
        return new IntrospectionResultToSchema().createSchemaDefinition(result);
    }

    private static List<Map<String, String>> fieldNames(String... fields) {
        return Stream.of(fields).map(field -> Map.of("name", field)).toList();
    }

    private static Map<String, Object> applied(String directive, String argument, String value) {
        return Map.of("name", directive, "args", List.of(Map.of("name", argument, "value", value)));
    }

    private static void assertDeprecated(Map<String, Object> value) {
        assertThat(value).containsEntry("isDeprecated", true).containsEntry("deprecationReason", "No longer supported");
    }

    private static void assertCurrent(Map<String, Object> value) {
        assertThat(value).containsEntry("isDeprecated", false).containsEntry("deprecationReason", null);
    }

    private static void assertIntrospectionDisabled(ExecutionResult result) {
        assertThat(result.getErrors()).first().isInstanceOfSatisfying(IntrospectionDisabledError.class,
                error -> assertThat(error.getErrorType().toString()).isEqualTo("IntrospectionDisabled"));
    }

    private static void assertIncludeDeprecatedArgument(Map<String, Object> field) {
        Map<String, Object> argument = named(members(field, "args"), "includeDeprecated");
        assertThat(argument).containsEntry("defaultValue", "false");
        Map<String, Object> type = object(argument, "type");
        assertThat(type).containsEntry("kind", "NON_NULL").containsEntry("name", null);
        assertThat(object(type, "ofType")).containsEntry("kind", "SCALAR").containsEntry("name", "Boolean");
    }

    private static Map<String, Object> schema(ExecutionResult result) {
        assertSuccessfulResult(result);
        return object(result.getData(), "__schema");
    }

    private static Map<String, Object> named(List<Map<String, Object>> values, String name) {
        return values.stream().filter(value -> name.equals(value.get("name"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> members(Map<String, Object> value, String key) {
        return (List<Map<String, Object>>) value.get(key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Map<String, Object> value, String key) {
        return (Map<String, Object>) value.get(key);
    }

    private static Map<String, Object> object(Map<String, Object> value, String list, String name, String field) {
        return object(named(members(value, list), name), field);
    }
}

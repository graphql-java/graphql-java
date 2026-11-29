package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionNormalizationCapture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.contract.helper.VirtualPetAgeVisibility;
import graphql.execution.AbortExecutionException;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.execution.directives.QueryDirectives;
import graphql.language.Field;
import graphql.language.OperationDefinition;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.normalized.ExecutableNormalizedOperationFactory.Options;
import graphql.normalized.incremental.NormalizedDeferredExecution;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.QueryComplexityLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.schema.FieldCoordinates.coordinates;
import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class NormalizationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/normalization-documents.yaml");

    private static final String FIXTURE = "/graphql/contract/execution/normalized-selections.yaml";
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("normalizationCases")
    public void requestsBuildTheExpectedNormalizedSelections(String label, String mode, String sdl, ContractFixture fixture) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(sdl, WIRING).instrumentation(capture).build();
        String format = fixture.text("format");
        boolean incremental = mode.equals("defer enabled");
        ExecutionInput input = request(fixture.text("query").strip(), fixture.values("variables"), incremental);
        Options original = Options.defaultOptions();
        Options options = optionsForMode(original, mode);

        try {
            Options.setDefaultOptions(options);
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulResult(result);
            ExecutableNormalizedOperation operation = capture.getOperation();
            assertThat(operation).isNotNull();
            List<ExecutableNormalizedField> fields = allFields(operation);
            List<String> expected = fixture.strings("expectedFields");
            boolean sortTypes = fixture.flag("sortTypes");
            assertThat(fields).extracting(field -> fieldText(field, operation, graphQL.getGraphQLSchema(), format, sortTypes))
                    .containsExactlyElementsOf(expected);
            verifyAdditionalExpectation(fixture.text("verify").strip(), fields, operation);
            assertSharedDeferredExecutions(fixture, fields);
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @Test
    public void operationNormalizationRejectsDuplicateDeferredLabels() throws Exception {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-normalization-rejects-duplicate-deferred-labels-schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("operation-normalization-rejects-duplicate-deferred-labels-query"), Map.of(), false);
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(original.deferSupport(true));
            Throwable failure = graphQL.executeAsync(input).handle((result, throwable) -> throwable)
                    .get(5, TimeUnit.SECONDS);

            assertThat(failure).isNotNull();
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            assertThat(cause).isInstanceOf(AssertException.class)
                    .hasMessage("Internal error: should never happen: Duplicated @defer labels are not allowed: [DogField$defer$DogData]");
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void requestIndexesTheSameFragmentFieldAtEveryResponsePosition(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("request-indexes-the-same-fragment-field-at-every-response-position-schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("request-indexes-the-same-fragment-field-at-every-response-position-query"), Map.of(), mode.equals("defer enabled"));
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("foo", Map.of("subFoo", "subFoo", "moreFoos", Map.of("subFoo", "subFoo"))));
            ExecutableNormalizedOperation operation = capture.getOperation();
            var astIndex = operation.getFieldToNormalizedField();
            assertThat(astIndex.keys()).hasSize(4);
            Field fragmentField = astIndex.keySet().stream().filter(field -> field.getName().equals("subFoo")).findFirst().orElseThrow();
            assertThat(astIndex.get(fragmentField)).extracting(ExecutableNormalizedField::getLevel).containsExactly(2, 3);
            var mergedIndex = operation.getNormalizedFieldToMergedField();
            assertThat(allFields(operation)).extracting(field -> mergedIndex.get(field).getResultKey())
                    .containsExactly("foo", "subFoo", "moreFoos", "subFoo");
            var coordinatesIndex = operation.getCoordinatesToNormalizedFields();
            assertThat(coordinatesIndex.size()).isEqualTo(4);
            assertThat(coordinatesIndex.get(coordinates("Query", "foo"))).hasSize(1);
            assertThat(coordinatesIndex.get(coordinates("Foo", "moreFoos"))).hasSize(1);
            assertThat(coordinatesIndex.get(coordinates("Foo", "subFoo"))).hasSize(2);
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void normalizedIndexConsolidatesInterfaceSelectionsAndFiltersChildrenByObjectType(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("normalized-index-consolidates-interface-selections-and-filters-children-by-object-type-schema"), WIRING).instrumentation(capture).build();
        boolean incremental = mode.equals("defer enabled");
        ExecutionInput interfaceSelection = request(DOCUMENTS.text("normalized-index-consolidates-interface-selections-and-filters-children-by-object-type-query"), Map.of(), incremental);
        ExecutionInput conditionalSelections = request(DOCUMENTS.text("normalized-index-consolidates-interface-selections-and-filters-children-by-object-type-query-2"), Map.of(), incremental);
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult interfaceResult = graphQL.execute(interfaceSelection);
            ExecutableNormalizedOperation interfaceOperation = capture.getOperation();
            ExecutionResult conditionalResult = graphQL.execute(conditionalSelections);
            ExecutableNormalizedOperation conditionalOperation = capture.getOperation();

            assertSuccessfulData(interfaceResult, Map.of("pets", List.of(Map.of("id", "id"))));
            assertSuccessfulData(conditionalResult, Map.of("pets", List.of(Map.of("id", "id", "name", "name", "meow", "meow"))));
            var astIndex = interfaceOperation.getFieldToNormalizedField();
            assertThat(astIndex.size()).isEqualTo(2);
            assertThat(astIndex.values()).extracting(ExecutableNormalizedField::printDetails).containsExactly("Query.pets", "[Cat, Dog].id");
            ExecutableNormalizedField pets = conditionalOperation.getTopLevelFields().get(0);
            assertThat(pets.getChildren()).extracting(ExecutableNormalizedField::getName).containsExactly("id", "name", "woof", "meow");
            assertThat(pets.getChildren("Dog")).extracting(ExecutableNormalizedField::getName).containsExactly("id", "name", "woof");
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void normalizedIndexUsesSchemaIntrospectionFieldDefinitions(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("normalized-index-uses-schema-introspection-field-definitions-schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("normalized-index-uses-schema-introspection-field-definitions-query"), Map.of(), mode.equals("defer enabled"));
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("__typename", "Query", "alias", "Query",
                    "__schema", Map.of("queryType", Map.of("name", "Query")), "__type", Map.of("name", "Query")));
            GraphQLSchema schema = graphQL.getGraphQLSchema();
            ExecutableNormalizedOperation operation = capture.getOperation();
            assertThat(operation.getFieldToNormalizedField().size()).isEqualTo(14);
            assertThat(operation.getTopLevelFields()).extracting(ExecutableNormalizedField::getResultKey)
                    .containsExactly("__typename", "alias", "__schema", "__type");
            assertThat(operation.getTopLevelFields()).allSatisfy(field -> assertThat(field.getObjectTypeNames()).containsExactly("Query"));
            assertThat(operation.getTopLevelFields()).extracting(field -> field.getFieldDefinitions(schema).get(0))
                    .containsExactly(schema.getIntrospectionTypenameFieldDefinition(), schema.getIntrospectionTypenameFieldDefinition(),
                            schema.getIntrospectionSchemaFieldDefinition(), schema.getIntrospectionTypeFieldDefinition());
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void normalizedIndexReusesSelectionsOnRecursiveInterfaces(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("normalized-index-reuses-selections-on-recursive-interfaces-schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("normalized-index-reuses-selections-on-recursive-interfaces-query"), Map.of(), mode.equals("defer enabled"));
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("foo", Map.of("field", Map.of("id", "id"))));
            assertThat(capture.getOperation().getNormalizedFieldToMergedField()).hasSize(3);
            assertThat(capture.getOperation().getFieldToNormalizedField().size()).isEqualTo(6);
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @Test
    public void operationNormalizationUsesVirtualFieldsSuppliedByFieldVisibility() {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        DataFetcher<Integer> age = environment -> 1;
        GraphQLCodeRegistry code = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(coordinates("Pet", "age"), age).build();
        RuntimeWiring wiring = WIRING.transform(builder -> builder.fieldVisibility(new VirtualPetAgeVisibility()).codeRegistry(code));
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-normalization-uses-virtual-fields-supplied-by-field-visibility-schema"), wiring)
                .instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("operation-normalization-uses-virtual-fields-supplied-by-field-visibility-query"), Map.of(), false);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("pet", Map.of("id", "id", "name", "name", "age", 1)));
        List<ExecutableNormalizedField> fields = capture.getOperation().getTopLevelFields().get(0).getChildren();
        assertThat(fields).extracting(ExecutableNormalizedField::getFieldName).containsExactly("id", "name", "age");
        assertThat(fields.get(2).getFieldDefinitions(graphQL.getGraphQLSchema())).singleElement().satisfies(field -> {
            assertThat(field.getName()).isEqualTo("age");
            assertThat(field.getType()).isSameAs(Scalars.GraphQLInt);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("limitCases")
    public void operationEnforcesNormalizationDepthAndFieldBudgets(
            String label, String mode, String schema, String query, int depth, int fields, String error) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(schema, WIRING).instrumentation(capture).build();
        ExecutionInput input = request(query, Map.of(), mode.equals("defer enabled"));
        Options original = Options.defaultOptions();
        Options options = optionsForMode(original, mode).maxChildrenDepth(depth).maxFieldsCount(fields);

        try {
            Options.setDefaultOptions(options);
            ExecutionResult result = graphQL.execute(input);

            if (error.isEmpty()) {
                assertSuccessfulResult(result);
                assertThat(capture.getOperation()).isNotNull();
            } else {
                assertRequestError(result);
                assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(AbortExecutionException.class,
                        exception -> assertThat(exception.getMessage()).contains(error));
            }
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void operationRecordsNormalizationDepthAndFieldCount(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-records-normalization-depth-and-field-count-schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = request(DOCUMENTS.text("operation-records-normalization-depth-and-field-count-query"), Map.of(), mode.equals("defer enabled"));
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulResult(result);
            assertThat(capture.getOperation().getOperationDepth()).isEqualTo(7);
            assertThat(capture.getOperation().getOperationFieldCount()).isEqualTo(8);
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modes")
    public void normalizationCapturesEachAstDirectiveOnceAcrossRepeatedFragmentSpreads(String mode) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("normalization-captures-each-ast-directive-once-across-repeated-fragment-spreads-schema"), WIRING)
                .instrumentation(capture).build();
        boolean incremental = mode.equals("defer enabled");
        ExecutionInput topRepeated = request(DOCUMENTS.text("normalization-captures-each-ast-directive-once-across-repeated-fragment-spreads-query"), Map.of(), incremental);
        ExecutionInput deepRepeated = request(DOCUMENTS.text("normalization-captures-each-ast-directive-once-across-repeated-fragment-spreads-query-2"), Map.of(), incremental);
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult top = graphQL.execute(topRepeated);
            ExecutableNormalizedOperation topOperation = capture.getOperation();
            ExecutionResult deep = graphQL.execute(deepRepeated);
            ExecutableNormalizedOperation deepOperation = capture.getOperation();

            assertSuccessfulData(top, Map.of("foo", "foo"));
            assertSuccessfulData(deep, Map.of("nest", Map.of("hello", "hello")));
            List<GraphQLDirective> topDirectives = immediateIncludes(topOperation, topOperation.getTopLevelFields().get(0));
            assertThat(topDirectives).hasSize(1);
            List<GraphQLDirective> deepDirectives = immediateIncludes(deepOperation, deepOperation.getTopLevelFields().get(0).getChildren().get(0));
            assertThat(deepDirectives).hasSize(2).doesNotHaveDuplicates();
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    @SuppressWarnings("deprecation")
    private static List<GraphQLDirective> immediateIncludes(ExecutableNormalizedOperation operation, ExecutableNormalizedField field) {
        Map<String, List<GraphQLDirective>> byName = operation.getQueryDirectives(field).getImmediateDirectivesByName();
        assertThat(byName).containsOnlyKeys("include");
        return byName.get("include");
    }

    private static Stream<Arguments> limitCases() {
        return modes().flatMap(mode -> {
            String animalSchema = DOCUMENTS.text("limit-cases-schema");
            String namedAnimalSchema = DOCUMENTS.text("limit-cases-schema-2");
            String wideQuery = wideNormalizedQuery();
            String simple = DOCUMENTS.text("limit-cases-schema-3");
            String recursive = DOCUMENTS.text("limit-cases-schema-4");
            return Stream.of(
                    depthCase(mode, animalSchema, 49, ""),
                    depthCase(mode, animalSchema, 50, ""),
                    depthCase(mode, animalSchema, 51, "depth exceeded. 51 > 50"),
                    arguments("wide query within depth budget (" + mode + ")", mode, namedAnimalSchema,
                            wideQuery, 5, 100_000, ""),
                    arguments("wide query exceeds normalized field budget (" + mode + ")", mode, namedAnimalSchema,
                            wideQuery, Integer.MAX_VALUE, 2013, "Maximum field count exceeded. 2014 > 2013"),
                    arguments("two fields with a budget of one (" + mode + ")", mode, simple,
                            DOCUMENTS.text("limit-cases-query"), Integer.MAX_VALUE, 1, "Maximum field count exceeded. 2 > 1"),
                    arguments("three fields with a budget of three (" + mode + ")", mode,
                            DOCUMENTS.text("limit-cases-schema-5"),
                            DOCUMENTS.text("limit-cases-query-2"), Integer.MAX_VALUE, 3, ""),
                    arguments("introspection fields count toward the budget (" + mode + ")", mode, simple,
                            DOCUMENTS.text("standard-introspection-query"), Integer.MAX_VALUE, 188, "Maximum field count exceeded. 189 > 188"),
                    arguments("default normalized field budget (" + mode + ")", mode, recursive,
                            expandingFragments(), Integer.MAX_VALUE, Options.DEFAULT_MAX_FIELDS_COUNT, "Maximum field count exceeded. 100001 > 100000"),
                    arguments("reconfigured default normalized field budget (" + mode + ")", mode, recursive,
                            DOCUMENTS.text("limit-cases-query-3"), Integer.MAX_VALUE, 2, "Maximum field count exceeded. 3 > 2"));
        });
    }

    private static Arguments depthCase(String mode, String schema, int depth, String error) {
        String query = DOCUMENTS.text("depth-case-query") + DOCUMENTS.text("depth-case-query-2").repeat(depth - 2) + "name" + DOCUMENTS.text("depth-case-query-3").repeat(depth);
        return arguments("depth " + depth + " with a limit of 50 (" + mode + ")", mode, schema, query, 50, 100_000, error);
    }

    private static String wideNormalizedQuery() {
        String extraFields = IntStream.range(0, 1000).mapToObj(index -> DOCUMENTS.text("wide-query-field-template").formatted(index)).collect(joining("\n"));
        return DOCUMENTS.text("wide-normalized-query-query").formatted(extraFields);
    }

    private static String expandingFragments() {
        StringBuilder query = new StringBuilder(DOCUMENTS.text("expanding-fragments-query"));
        for (int level = 1; level < 12; level++) {
            query.append(DOCUMENTS.text("expanding-fragment-definition").formatted(level, level + 1, level + 1, level + 1));
        }
        return query.append(DOCUMENTS.text("expanding-fragments-query-2")).toString();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("argumentCases")
    public void operationNormalizationUsesCoercedArguments(
            String label, String mode, String schema, String query, Map<String, Object> variables, String fieldName,
            Map<String, Object> expectedArguments) {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        AtomicReference<Map<String, Object>> fetchedArguments = new AtomicReference<>();
        String parentType = fieldName.equals("nested search") ? "Dog" : "Query";
        String fetchField = fieldName.equals("nested search") ? "search" : fieldName;
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring())
                .type(parentType, type -> type.dataFetcher(fetchField, environment -> {
                    fetchedArguments.set(environment.getArguments());
                    return fetchField.equals("search") ? true : "hello";
                })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(schema, wiring).instrumentation(capture).build();
        ExecutionInput input = request(query, variables, mode.equals("defer enabled"));
        Options original = Options.defaultOptions();

        try {
            Options.setDefaultOptions(optionsForMode(original, mode));
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulResult(result);
            ExecutableNormalizedOperation operation = capture.getOperation();
            ExecutableNormalizedField field = allFields(operation).stream()
                    .filter(candidate -> candidate.getName().equals(fetchField)).findFirst().orElseThrow();
            assertThat(field.getResolvedArguments()).isEqualTo(expectedArguments);
            assertThat(fetchedArguments.get()).isEqualTo(expectedArguments);
            if (fieldName.equals("nested search")) {
                assertThat(operation.getTopLevelFields().get(0).getResolvedArguments()).containsEntry("id", "123");
            }
        } finally {
            Options.setDefaultOptions(original);
        }
    }

    private static Stream<Arguments> argumentCases() {
        String inputTypes = DOCUMENTS.text("argument-cases-schema");
        String implicitDefaults = DOCUMENTS.text("argument-cases-schema-2");
        String defaultQuery = DOCUMENTS.text("argument-cases-query");
        Map<String, Object> explicitNulls = new LinkedHashMap<>();
        explicitNulls.put("varIds", null);
        explicitNulls.put("otherVar", null);
        Map<String, Object> nullArgs = new LinkedHashMap<>();
        nullArgs.put("arg", Collections.singletonMap("ids", null));
        nullArgs.put("otherArg", null);
        return modes().flatMap(mode -> Stream.of(
                arguments("literal and variable input object arguments (" + mode + ")", mode,
                        DOCUMENTS.text("argument-cases-schema-3") + inputTypes,
                        DOCUMENTS.text("argument-cases-query-2"), Map.of("var1", Map.of("bar", 123), "var2", normalizedInput("foo", 123)), "nested search",
                        Map.of("arg1", normalizedInput("foo", 123), "arg2", normalizedInput("foo", 123), "arg3", normalizedInput("foo", 123))),
                arguments("omitted variables use resolver defaults (" + mode + ")", mode, implicitDefaults, defaultQuery, Map.of(), "hello",
                        Map.of("arg", Map.of("ids", List.of("defaultId")), "otherArg", "otherValue")),
                arguments("explicit null variables suppress resolver defaults (" + mode + ")", mode, implicitDefaults, defaultQuery,
                        explicitNulls, "hello", nullArgs),
                arguments("variables and literals in nested lists (" + mode + ")", mode,
                        DOCUMENTS.text("argument-cases-schema-4") + inputTypes,
                        DOCUMENTS.text("argument-cases-query-3"), Map.of("var1", List.of(normalizedInput("foo3", 789)), "var2", "2"), "search",
                        Map.of("arg1", List.of("1", "2"), "arg2", List.of(List.of(normalizedInput("foo1", 123), normalizedInput("foo2", 456))),
                                "arg3", List.of(normalizedInput("foo3", 789)))),
                arguments("singleton variables become nested lists (" + mode + ")", mode,
                        DOCUMENTS.text("argument-cases-schema-5") + inputTypes,
                        DOCUMENTS.text("argument-cases-query-4"), Map.of("var1", List.of(normalizedInput("foo1", 123)), "var2", "2"), "search",
                        Map.of("arg1", List.of(List.of(normalizedInput("foo1", 123))), "arg2", List.of(List.of("1"), List.of("2"))))));
    }

    private static Map<String, Object> normalizedInput(String text, int number) {
        return Map.of("foo", text, "input2", Map.of("bar", number));
    }

    private static Stream<String> modes() {
        return Stream.of("default", "defer disabled", "defer enabled");
    }

    private static Options optionsForMode(Options original, String mode) {
        return mode.equals("default") ? original : original.deferSupport(mode.equals("defer enabled"));
    }


    private static Stream<Arguments> normalizationCases() {
        return ContractFixture.read(FIXTURE).rows("cases").flatMap(NormalizationContractTest::fixtureCases);
    }

    private static Stream<Arguments> fixtureCases(ContractFixture fixture) {
        String label = fixture.text("id") + " " + fixture.text("name");
        String sdl = fixture.text("schema").strip();
        if (fixture.text("format").equals("defer")) {
            return Stream.of(arguments(label, "defer enabled", sdl, fixture));
        }
        return modes().map(mode -> arguments(label + " (" + mode + ")", mode, sdl, fixture));
    }

    private static ExecutionInput request(String query, Map<String, Object> variables, boolean incremental) {
        return ExecutionInput.newExecutionInput(query).variables(variables)
                .graphQLContext(context -> context
                        .put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, incremental)
                        .put(QueryComplexityLimits.KEY, QueryComplexityLimits.NONE)
                        .put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger()))
                .build();
    }

    private static List<ExecutableNormalizedField> allFields(ExecutableNormalizedOperation operation) {
        List<ExecutableNormalizedField> ordered = new ArrayList<>();
        operation.getTopLevelFields().forEach(field -> addFieldAndChildren(ordered, field));
        return ordered;
    }

    private static void addFieldAndChildren(List<ExecutableNormalizedField> ordered, ExecutableNormalizedField field) {
        ordered.add(field);
        field.getChildren().forEach(child -> addFieldAndChildren(ordered, child));
    }

    private static String fieldText(ExecutableNormalizedField field, ExecutableNormalizedOperation operation,
                                    GraphQLSchema schema, String format, boolean sortTypes) {
        return switch (format) {
            case "typed" -> "-".repeat(field.getLevel()) + field.printDetails() + ": " + possibleOutputTypes(field, schema);
            case "defer" -> (sortTypes ? fieldWithSortedObjectTypes(field) : field.printDetails()) + deferredDetails(field);
            case "directives" -> field.printDetails() + directiveDetails(operation.getQueryDirectives(field));
            default -> field.printDetails();
        };
    }

    private static String fieldWithSortedObjectTypes(ExecutableNormalizedField field) {
        List<String> types = field.getObjectTypeNames().stream().sorted().toList();
        String objectTypes = types.size() == 1 ? types.get(0) : types.toString();
        String alias = field.getAlias() == null ? "" : field.getAlias() + ": ";
        return alias + objectTypes + "." + field.getFieldName();
    }

    private static String possibleOutputTypes(ExecutableNormalizedField field, GraphQLSchema schema) {
        return field.getFieldDefinitions(schema).stream().map(GraphQLFieldDefinition::getType)
                .map(GraphQLTypeUtil::simplePrint).distinct().collect(joining(", "));
    }

    private static String deferredDetails(ExecutableNormalizedField field) {
        if (field.getDeferredExecutions() == null || field.getDeferredExecutions().isEmpty()) {
            return "";
        }
        return field.getDeferredExecutions().stream().sorted(deferredExecutionOrder())
                .map(defer -> "[label=" + defer.getLabel() + ";types=" + deferTypes(defer) + "]")
                .collect(joining(",", " defer{", "}"));
    }

    private static Comparator<NormalizedDeferredExecution> deferredExecutionOrder() {
        Comparator<NormalizedDeferredExecution> labelOrder = Comparator.comparing(NormalizedDeferredExecution::getLabel,
                Comparator.nullsFirst(Comparator.naturalOrder()));
        Comparator<NormalizedDeferredExecution> typeOrder = Comparator
                .comparingInt((NormalizedDeferredExecution defer) -> defer.getPossibleTypes().size())
                .thenComparing(NormalizationContractTest::deferTypes);
        return typeOrder.thenComparing(labelOrder);
    }

    private static String deferTypes(NormalizedDeferredExecution defer) {
        return defer.getPossibleTypes().stream().map(GraphQLObjectType::getName).sorted().toList().toString();
    }

    private static String directiveDetails(QueryDirectives directives) {
        if (directives == null || directives.getImmediateAppliedDirectivesByName().isEmpty()) {
            return "";
        }
        return directives.getImmediateAppliedDirectivesByName().values().stream().flatMap(List::stream)
                .map(directive -> " @" + directive.getName() + "(" + directiveArguments(directive) + ")")
                .collect(joining(" ", " ", ""));
    }

    private static String directiveArguments(QueryAppliedDirective directive) {
        return directive.getArguments().stream().map(argument -> argument.getName() + " : \"" + argument.getValue() + "\"")
                .collect(joining(","));
    }

    private static void verifyAdditionalExpectation(String expectation, List<ExecutableNormalizedField> fields,
                                                    ExecutableNormalizedOperation operation) {
        switch (expectation) {
            case "named query X_28" -> {
                assertThat(operation.getOperation()).isEqualTo(OperationDefinition.Operation.QUERY);
                assertThat(operation.getOperationName()).isEqualTo("X_28");
            }
            case "named mutation TestMutation" -> {
                assertThat(operation.getOperation()).isEqualTo(OperationDefinition.Operation.MUTATION);
                assertThat(operation.getOperationName()).isEqualTo("TestMutation");
            }
            case "optional argument omitted" -> assertThat(fields.get(0).getResolvedArguments()).isEmpty();
            case "same defer shared by name and age" ->
                    assertThat(fields.get(2).getDeferredExecutions()).contains(onlyDefer(fields.get(1)));
            case "each breed shares one defer with name" ->
                    assertThat(fields.get(1).getDeferredExecutions()).contains(onlyDefer(fields.get(2)), onlyDefer(fields.get(3)));
            case "separate defers for name and breed" ->
                    assertThat(onlyDefer(fields.get(1))).isNotSameAs(onlyDefer(fields.get(2)));
            default -> assertThat(expectation).isEmpty();
        }
    }

    private static void assertSharedDeferredExecutions(ContractFixture fixture, List<ExecutableNormalizedField> fields) {
        List<NormalizedDeferredExecution> representatives = fixture.strings("sharedDefers").stream()
                .map(group -> assertSharedDeferredExecution(group, fields)).toList();
        assertThat(representatives).doesNotHaveDuplicates();
    }

    private static NormalizedDeferredExecution assertSharedDeferredExecution(String group, List<ExecutableNormalizedField> fields) {
        List<NormalizedDeferredExecution> groupMembers = Stream.of(group.split(" "))
                .map(index -> deferredExecution(fields, index)).toList();
        NormalizedDeferredExecution shared = groupMembers.get(0);
        assertThat(groupMembers).allSatisfy(member -> assertThat(member).isSameAs(shared));
        return shared;
    }

    private static NormalizedDeferredExecution deferredExecution(List<ExecutableNormalizedField> fields, String index) {
        String[] parts = index.split(":");
        ExecutableNormalizedField field = fields.get(Integer.parseInt(parts[0]));
        return field.getDeferredExecutions().stream().sorted(deferredExecutionOrder()).toList().get(Integer.parseInt(parts[1]));
    }

    private static NormalizedDeferredExecution onlyDefer(ExecutableNormalizedField field) {
        assertThat(field.getDeferredExecutions()).hasSize(1);
        return field.getDeferredExecutions().iterator().next();
    }
}

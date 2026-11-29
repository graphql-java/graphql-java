package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.analysis.MaxQueryComplexityInstrumentation;
import graphql.analysis.MaxQueryDepthInstrumentation;
import graphql.analysis.QueryComplexityInfo;
import graphql.contract.helper.AbortWithExtensionsInstrumentation;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.LargeOperationCapture;
import graphql.contract.helper.LargeOperationVariables;
import graphql.contract.helper.ValidationCapture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.execution.ResultPath;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.fieldvalidation.FieldAndArguments;
import graphql.execution.instrumentation.fieldvalidation.FieldValidationEnvironment;
import graphql.execution.instrumentation.fieldvalidation.FieldValidationInstrumentation;
import graphql.execution.instrumentation.fieldvalidation.SimpleFieldValidation;
import graphql.introspection.BadFaithIntrospectionError;
import graphql.introspection.IntrospectionWithDirectivesSupport;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.InlineFragment;
import graphql.language.Node;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.StringValue;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.validation.OperationValidationRule;
import graphql.validation.QueryComplexityLimits;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import graphql.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT;
import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Execution(ExecutionMode.SAME_THREAD)
@Internal
public class ValidationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/validation-documents.yaml");

    private static final String VALIDATION_FIXTURES = "/graphql/contract/execution/validation/";
    private static final ContractFixture VALIDATION_SCHEMAS = ContractFixture.read(VALIDATION_FIXTURES + "schemas.yaml");
    private static final ContractFixture LARGE_DOCUMENTS = ContractFixture.read(VALIDATION_FIXTURES + "large-documents.yaml");
    private static final List<String> VALIDATION_CASE_FILES = List.of(
            "operation-shape.yaml",
            "arguments-and-variables.yaml",
            "directives.yaml",
            "fields-and-fragments.yaml",
            "complexity-limits.yaml");
    private static final Map<String, GraphQL> VALIDATION_ENGINES = new HashMap<>();

    private static final GraphQL FRAGMENT_GRAPHQL = ContractSchema.graphQL(DOCUMENTS.text("fragment-graphql"), RuntimeWiring.newRuntimeWiring().build());

    private static final String VARIABLE_DIRECTIVE_SCHEMA = DOCUMENTS.text("variable-directive-schema");
    private static final String REPEATABLE_DIRECTIVE_SCHEMA = DOCUMENTS.text("repeatable-directive-schema");
    private static final String ANALYSIS_SCHEMA = DOCUMENTS.text("analysis-schema");
    private static final String COMPLEXITY_QUERY = DOCUMENTS.text("complexity-query");
    private static final String DEPTH_QUERY = DOCUMENTS.text("depth-query");
    private static final String FIELD_VALIDATION_SCHEMA = DOCUMENTS.text("field-validation-schema");
    private static final String FIELD_VALIDATION_QUERY = DOCUMENTS.text("field-validation-query");
    private static final String INTRO_SCHEMA = DOCUMENTS.text("intro-schema");
    private static final GraphQL INTRO_GRAPHQL = ContractSchema.graphQL(INTRO_SCHEMA, RuntimeWiring.newRuntimeWiring().build());
    private static final GraphQL ABSTRACT_INTRO_GRAPHQL = abstractIntrospectionGraphQL();
    private static final String TWO_TYPE_LOOKUPS = DOCUMENTS.text("two-type-lookups");
    private static final String RESTRICTED_INTROSPECTION =
            DOCUMENTS.text("restricted-introspection");

    private static final ParserOptions LARGE_OPERATION_PARSER_OPTIONS = ParserOptions.getDefaultOperationParserOptions()
            .transform(builder -> builder.maxTokens(100_000));
    private static GraphQL largeGraphQL;

    // Validation matrix

    @ParameterizedTest(name = "{0}")
    @MethodSource("validationCases")
    public void validatesRequestsThroughOperationExecution(String source, ContractFixture testCase) throws IOException {
        assumeFalse(testCase.has("disabledReason"), () -> testCase.text("disabledReason"));

        GraphQL graphQL = validationGraphQL(testCase.text("schema"));
        AtomicInteger fetches = new AtomicInteger();
        ExecutionInput input = validationRequest(testCase, graphQL.getGraphQLSchema(), fetches);
        List<ContractFixture> expectedErrors = testCase.rows("errors").toList();
        int originalErrorLimit = Validator.getMaxValidationErrors();

        ExecutionResult result;
        try {
            if (testCase.has("errorLimit")) {
                Validator.setMaxValidationErrors(testCase.integer("errorLimit"));
            }
            result = graphQL.execute(input);
        } finally {
            Validator.setMaxValidationErrors(originalErrorLimit);
        }

        if (testCase.flag("badFaith")) {
            assertRequestError(result);
            assertThat(fetches).hasValue(0);
            assertThat(result.getErrors()).singleElement().isInstanceOf(BadFaithIntrospectionError.class);
            return;
        }
        if (expectedErrors.isEmpty()) {
            assertSuccessfulResult(result);
            assertThat(result.<Object>getData()).isNotNull();
            if (testCase.flag("subscription")) {
                assertThat(result.<Object>getData()).isInstanceOf(Publisher.class);
                assertThat(fetches).hasValue(1);
            }
            return;
        }
        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertValidationErrors(result, expectedErrors);
    }

    // Parser and validation outcomes

    @ParameterizedTest(name = "{0}")
    @MethodSource("parseAndValidationOutcomes")
    public void parserAndValidatorReportTheFailureAtTheCorrectStage(String scenario, String query, String outcome) {
        ValidationCapture capture = new ValidationCapture();
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("hi", environment -> {
                    fetches.incrementAndGet();
                    return "hello";
                }).dataFetcher("hero", environment -> {
                    fetches.incrementAndGet();
                    return Map.of("name", "Leia");
                })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(
                DOCUMENTS.text("parser-and-validator-report-the-failure-at-the-correct-stage-schema"), wiring)
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(Map.of("var1", 1)).build();

        ExecutionResult result = graphQL.execute(input);

        if (outcome.equals("syntax")) {
            assertRequestError(result);
            assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class,
                    error -> assertThat(error.getMessage()).contains("Invalid syntax"));
            assertThat(capture.getDocument()).isNull();
            assertThat(fetches).hasValue(0);
            return;
        }
        assertThat(capture.getDocument()).isNotNull();
        assertThat(capture.getRawVariables()).isEqualTo(Map.of("var1", 1));
        assertThat(capture.getErrors()).isEqualTo(result.getErrors());
        if (outcome.equals("subselection")) {
            assertSingleValidationError(result, ValidationErrorType.SubselectionRequired);
            assertThat(fetches).hasValue(0);
            return;
        }
        Object expected = outcome.equals("hi") ? Map.of("hi", "hello") : Map.of("hero", Map.of("name", "Leia"));
        assertSuccessfulData(result, expected);
        assertThat(fetches).hasValue(1);
    }

    // Fragment stack safety

    @ParameterizedTest(name = "{0}")
    @MethodSource("longRootFragmentSelections")
    public void validatesLongRootChainsForQueriesAndSubscriptions(String operation, String type, String selection,
                                                                  @Nullable ValidationErrorType error) {
        GraphQL graphQL = validationGraphQLForRootFragments();
        AtomicInteger fetches = new AtomicInteger();
        String query = operation + DOCUMENTS.text("validates-long-root-chains-for-queries-and-subscriptions-query") + fragmentChain(1501, type, selection);
        ExecutionInput input = ExecutionInput.newExecutionInput(query)
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, fetches)).build();

        ExecutionResult result = graphQL.execute(input);

        if (error != null) {
            assertSingleValidationError(result, error);
            assertThat(fetches).hasValue(0);
            return;
        }
        assertSuccessfulResult(result);
        if (operation.equals("subscription")) {
            assertThat(result.<Object>getData()).isInstanceOf(Publisher.class);
            assertThat(fetches).hasValue(1);
        } else {
            assertThat(result.<Map<String, Object>>getData()).containsKey(selection.startsWith("__schema") ? "__schema" : "node");
        }
    }

    @ParameterizedTest(name = "long chain selection {0}")
    @MethodSource("longFragmentComplexities")
    public void longFragmentIndirectionPreservesAllThreeLimits(String selection, int fields, int occurrences, int depth) {
        String query = DOCUMENTS.text("long-fragment-indirection-preserves-all-three-limits-query") + selection + DOCUMENTS.text("long-fragment-indirection-preserves-all-three-limits-query-2") + fragmentChain(1501, "name");
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(builder ->
                builder.maxMergedFieldCount(fields).maxFieldOccurrences(occurrences).maxDepth(depth));
        ExecutionInput exact = fragmentRequest(query, limits);
        ExecutionInput belowFields = fragmentRequest(query, limits.transform(builder -> builder.maxMergedFieldCount(fields - 1)));
        ExecutionInput belowOccurrences = fragmentRequest(query, limits.transform(builder -> builder.maxFieldOccurrences(occurrences - 1)));
        ExecutionInput belowDepth = fragmentRequest(query, limits.transform(builder -> builder.maxDepth(depth - 1)));

        ExecutionResult accepted = FRAGMENT_GRAPHQL.execute(exact);
        ExecutionResult fieldError = FRAGMENT_GRAPHQL.execute(belowFields);
        ExecutionResult occurrenceError = FRAGMENT_GRAPHQL.execute(belowOccurrences);
        ExecutionResult depthError = FRAGMENT_GRAPHQL.execute(belowDepth);

        assertSuccessfulResult(accepted);
        assertThat(accepted.<Map<String, Object>>getData()).containsKey("node");
        assertSingleValidationError(fieldError, ValidationErrorType.MaxQueryMergedFieldCountExceeded);
        assertSingleValidationError(occurrenceError, ValidationErrorType.MaxQueryFieldOccurrencesExceeded);
        assertSingleValidationError(depthError, ValidationErrorType.MaxQueryDepthExceeded);
    }

    @ParameterizedTest(name = "fragment definitions first={0}")
    @ValueSource(booleans = {false, true})
    public void variableValidationThroughLongChainsIsScopedPerOperation(boolean fragmentsFirst) {
        String operations = DOCUMENTS.text("variable-validation-through-long-chains-is-scoped-per-operation-query");
        String fragments = fragmentChain(1501, DOCUMENTS.text("variable-validation-through-long-chains-is-scoped-per-operation-selection"));
        String query = fragmentsFirst ? fragments + operations : operations + fragments;
        int lastLine = fragmentsFirst ? 1501 : 1503;
        int variableColumn = DOCUMENTS.text("variable-validation-through-long-chains-is-scoped-per-operation-query-2").length() + 1;
        ExecutionInput input = ExecutionInput.newExecutionInput(query).operationName("First")
                .variables(Map.of("enabled", true)).build();

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertSingleValidationError(result, ValidationErrorType.UndefinedVariable);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getLocations()).containsExactly(new SourceLocation(lastLine, variableColumn));
            assertThat(error.getQueryPath()).startsWith("node").endsWith("name");
        });
    }

    @Test
    public void longFragmentChainsPreserveBothMergeConflictLocations() {
        String lastSelection = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-selection");
        String query = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query") + fragmentChain(1501, lastSelection);
        ExecutionInput input = fragmentRequest(query, QueryComplexityLimits.DEFAULT);
        int column = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query-2").length() + 1;

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertSingleValidationError(result, ValidationErrorType.FieldsConflict);
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getLocations()).containsExactly(
                new SourceLocation(1502, column), new SourceLocation(1502, column + "same: name ".length())));
    }

    @Test
    public void unusedLongFragmentChainsReportUnusedDefinitionsUntilTheErrorCap() {
        String query = DOCUMENTS.text("unused-long-fragment-chains-report-unused-definitions-until-the-error-cap-query") + fragmentChain(1501, "name");
        ExecutionInput input = fragmentRequest(query, QueryComplexityLimits.DEFAULT);
        int errorLimit = Validator.getMaxValidationErrors();

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertRequestError(result);
        List<ValidationError> errors = result.getErrors().stream().map(ValidationError.class::cast).toList();
        assertThat(errors).hasSize(errorLimit);
        assertThat(errors.subList(0, errorLimit - 1)).extracting(ValidationError::getValidationErrorType)
                .containsOnly(ValidationErrorType.UnusedFragment);
        assertThat(errors.get(errorLimit - 1).getValidationErrorType()).isEqualTo(ValidationErrorType.MaxValidationErrorsReached);
    }

    @ParameterizedTest(name = "cycle at the end of a 1,000-fragment chain={0}")
    @ValueSource(booleans = {false, true})
    public void validatesAThousandFragmentDefinitionsWithAndWithoutACycle(boolean cycle) {
        String leaf = cycle ? "...Part500" : "name";
        String query = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query") + fragmentChain(1000, leaf);
        ExecutionInput input = fragmentRequest(query, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        if (cycle) {
            assertValidationErrorKind(result, ValidationErrorType.FragmentCycle);
            return;
        }
        assertSuccessfulData(result, Map.of("node", Map.of("name", "value")));
    }

    @Test
    public void rejectsDepthBeforeExpandingTheChildFragmentChain() {
        String query = DOCUMENTS.text("rejects-depth-before-expanding-the-child-fragment-chain-query") + fragmentChain(1501, "name");
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxMergedFieldCount(100_000).maxDepth(1));
        ExecutionInput input = fragmentRequest(query, limits);

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertSingleValidationError(result, ValidationErrorType.MaxQueryDepthExceeded);
    }

    @Test
    public void longChainOfShallowFragmentsExecutesOnASmallStack() throws Exception {
        String query = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query") + fragmentChain(1501, "name");
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxFieldOccurrences(2).maxMergedFieldCount(2).maxDepth(2));
        ExecutionInput input = fragmentRequest(query, limits);
        FutureTask<ExecutionResult> execution = new FutureTask<>(() -> FRAGMENT_GRAPHQL.execute(input));
        Thread thread = new Thread(null, execution, "contract-fragment-stack", 1024 * 1024);
        thread.setDaemon(true);

        thread.start();
        ExecutionResult result = execution.get(10, TimeUnit.SECONDS);

        assertSuccessfulData(result, Map.of("node", Map.of("name", "value")));
    }

    @Test
    public void nestedInlineFragmentsResolveTheSameSelectionOnTheRequestPath() {
        String inline = DOCUMENTS.text("inline-node-opening").repeat(30) + "name" + DOCUMENTS.text("inline-node-closing").repeat(30);
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxMergedFieldCount(2).maxDepth(2));
        ExecutionInput input = fragmentRequest(DOCUMENTS.text("nested-inline-fragments-query-template").formatted(inline), limits);

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("node", Map.of("name", "value")));
    }

    @Test
    public void validatesAndExecutesFiveThousandProgrammaticInlineFragments() {
        Document document = deepInlineFragmentDocument(5_000);
        ValidationCapture capture = new ValidationCapture(parsed -> document);
        GraphQL graphQL = FRAGMENT_GRAPHQL.transform(builder -> builder.instrumentation(capture));
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxMergedFieldCount(2).maxFieldOccurrences(2).maxDepth(2));
        ExecutionInput input = fragmentRequest(DOCUMENTS.text("validates-and-executes-five-thousand-programmatic-inline-fragments-query"), limits);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("node", Map.of("name", "value")));
        assertThat(capture.getDocument()).isSameAs(document);
        assertThat(capture.getErrors()).isEmpty();
    }

    @ParameterizedTest(name = "long chain ends with {0}")
    @MethodSource("brokenFragmentSpreads")
    public void reportsMissingAndCyclicSpreadsAtTheEndOfLongFragmentChains(String lastSelection, ValidationErrorType error) {
        String query = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query") + fragmentChain(1501, lastSelection);
        ExecutionInput input = fragmentRequest(query, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertValidationErrorKind(result, error);
    }

    @ParameterizedTest(name = "[{index}] selection={0}, error={1}")
    @MethodSource("invalidChainEndings")
    public void invalidSelectionAtEndOfLongChainReturnsValidationError(
            String lastSelection, ValidationErrorType expected, int errorCount) {
        String query = DOCUMENTS.text("long-fragment-chains-preserve-both-merge-conflict-locations-query") + fragmentChain(1501, lastSelection);
        ExecutionInput input = fragmentRequest(query, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = FRAGMENT_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).hasSize(errorCount).allSatisfy(error ->
                assertThat(error).isInstanceOfSatisfying(ValidationError.class, validationError ->
                        assertThat(validationError.getValidationErrorType()).isEqualTo(expected)));
    }

    @Test
    public void requestCanUseSnapshottedDefaultsOrDisableLimits() {
        QueryComplexityLimits original = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits.Builder beforeChange = QueryComplexityLimits.newLimitsWithDefaults();
        String query = DOCUMENTS.text("request-can-use-snapshotted-defaults-or-disable-limits-query");
        Map<String, Object> expectedData = Map.of("node", Map.of("name", "value"));
        try {
            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.DEFAULT.transform(
                    builder -> builder.maxFieldOccurrences(2)));
            ExecutionInput defaultLimits = ExecutionInput.newExecutionInput(query)
                    .root(Map.of("node", Map.of("name", "value")))
                    .build();
            ExecutionInput snapshottedLimits = fragmentRequest(query, beforeChange.build());
            ExecutionInput noLimits = fragmentRequest(query, QueryComplexityLimits.NONE);

            ExecutionResult defaulted = FRAGMENT_GRAPHQL.execute(defaultLimits);
            ExecutionResult snapshotted = FRAGMENT_GRAPHQL.execute(snapshottedLimits);
            ExecutionResult disabled = FRAGMENT_GRAPHQL.execute(noLimits);

            assertRequestError(defaulted);
            assertThat(defaulted.getErrors()).singleElement()
                    .isInstanceOfSatisfying(ValidationError.class, error ->
                            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.MaxQueryFieldOccurrencesExceeded));
            assertSuccessfulData(snapshotted, expectedData);
            assertSuccessfulData(disabled, expectedData);
        } finally {
            QueryComplexityLimits.setDefaultLimits(original);
        }
    }

    // Large operation boundaries

    @Test
    public void executesTheLargeRequestWithOnlyOrdinarySelectionsAndTypeNames() throws IOException {
        LargeOperationCapture capture = new LargeOperationCapture(false);
        GraphQL graphQL = largeOperationGraphQL().transform(builder ->
                builder.instrumentation(new ChainedInstrumentation(List.of(new LargeOperationVariables(), capture))));
        ExecutionInput input = largeOperationRequest(LARGE_DOCUMENTS.text("query-6"),
                LARGE_OPERATION_PARSER_OPTIONS, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = graphQL.execute(input);

        assertLargeOperationSucceeded(result);
        Document document = capture.document();
        assertThat(document.getDefinitionsOfType(OperationDefinition.class)).hasSize(1);
        assertThat(document.getDefinitionsOfType(FragmentDefinition.class)).hasSize(663);
        List<Field> fields = requestedFields(document);
        assertThat(fields).hasSize(5687);
        assertThat(fields).filteredOn(field -> field.getName().equals("__typename")).hasSize(393);
        assertThat(fields).extracting(Field::getName).doesNotContain("__schema", "__type");
    }

    @Test
    public void normalizesTheLargeRequestWithEveryConditionalSelectionRetained() throws IOException {
        LargeOperationCapture capture = new LargeOperationCapture(true);
        GraphQL graphQL = largeOperationGraphQL().transform(builder ->
                builder.instrumentation(new ChainedInstrumentation(List.of(new LargeOperationVariables(), capture))));
        ExecutionInput input = largeOperationRequest(LARGE_DOCUMENTS.text("query-6"),
                LARGE_OPERATION_PARSER_OPTIONS, QueryComplexityLimits.DEFAULT)
                .transform(builder -> builder.graphQLContext(context -> context.put(INTERNAL_VALIDATION_PREDICATE_HINT,
                        (Predicate<OperationValidationRule>) rule -> rule != OperationValidationRule.NO_UNUSED_VARIABLES)));

        ExecutionResult result = graphQL.execute(input);

        assertLargeOperationSucceeded(result);
        ExecutableNormalizedOperation operation = capture.normalized();
        assertThat(operation.getOperationFieldCount()).isEqualTo(5648);
        assertThat(operation.getOperationDepth()).isEqualTo(15);
        assertThat(normalizedFieldCount(operation.getTopLevelFields())).isEqualTo(3882);
    }

    @ParameterizedTest(name = "{0} at {2}")
    @MethodSource("validationBoundaries")
    public void operationAcceptsTheExactValidationBoundary(String metric,
            ObjIntConsumer<QueryComplexityLimits.Builder> setter, int limit, ValidationErrorType expected) throws IOException {
        GraphQL graphQL = largeOperationGraphQL();
        String query = LARGE_DOCUMENTS.text("query-6");
        QueryComplexityLimits allowed = QueryComplexityLimits.DEFAULT.transform(builder -> setter.accept(builder, limit));
        QueryComplexityLimits rejected = QueryComplexityLimits.DEFAULT.transform(builder -> setter.accept(builder, limit - 1));
        ExecutionInput admittedRequest = largeOperationRequest(query, LARGE_OPERATION_PARSER_OPTIONS, allowed);
        ExecutionInput deniedRequest = largeOperationRequest(query, LARGE_OPERATION_PARSER_OPTIONS, rejected);

        ExecutionResult admitted = graphQL.execute(admittedRequest);
        ExecutionResult denied = graphQL.execute(deniedRequest);

        assertLargeOperationSucceeded(admitted);
        assertRequestError(denied);
        assertThat(denied.getErrors()).singleElement()
                .isInstanceOfSatisfying(ValidationError.class, error ->
                        assertThat(error.getValidationErrorType()).as("%s", metric).isEqualTo(expected));
    }

    @ParameterizedTest(name = "{0} at {2}")
    @MethodSource("parserBoundaries")
    public void operationAcceptsTheExactParserBoundary(
            String limitName, ObjIntConsumer<ParserOptions.Builder> setter, int limit) throws IOException {
        GraphQL graphQL = largeOperationGraphQL();
        String query = LARGE_DOCUMENTS.text("query-6");
        ParserOptions allowed = LARGE_OPERATION_PARSER_OPTIONS.transform(builder -> setter.accept(builder, limit));
        ParserOptions rejected = LARGE_OPERATION_PARSER_OPTIONS.transform(builder -> setter.accept(builder, limit - 1));
        ExecutionInput admittedRequest = largeOperationRequest(query, allowed, QueryComplexityLimits.DEFAULT);
        ExecutionInput deniedRequest = largeOperationRequest(query, rejected, QueryComplexityLimits.DEFAULT);

        ExecutionResult admitted = graphQL.execute(admittedRequest);
        ExecutionResult denied = graphQL.execute(deniedRequest);

        assertLargeOperationSucceeded(admitted);
        assertRequestError(denied);
        assertThat(denied.getErrors()).as("%s", limitName).singleElement().isInstanceOf(InvalidSyntaxError.class);
    }

    @Test
    public void executesTheLargeFieldMergingRegressionRequest() throws IOException {
        GraphQL graphQL = ContractSchema.graphQL(LARGE_DOCUMENTS.text("schema-4"), RuntimeWiring.MOCKED_WIRING);
        ExecutionInput input = largeOperationRequest(LARGE_DOCUMENTS.text("query-4"),
                LARGE_OPERATION_PARSER_OPTIONS, QueryComplexityLimits.NONE);

        ExecutionResult result = graphQL.execute(input);

        assertLargeOperationSucceeded(result);
    }

    // JVM defaults and request overrides

    @Test
    public void operationsInheritJvmDefaultsAndJvmNone() {
        String query = DOCUMENTS.text("operations-inherit-jvm-defaults-and-jvm-none-query");
        QueryComplexityLimits saved = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits custom = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxDepth(2).maxMergedFieldCount(10));
        ExecutionInput input = ExecutionInput.newExecutionInput(query)
                .root(Map.of("node", Map.of("child", Map.of("name", "value"))))
                .build();
        try {
            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.DEFAULT);
            ExecutionResult accepted = FRAGMENT_GRAPHQL.execute(input);

            QueryComplexityLimits.setDefaultLimits(custom);
            ExecutionResult rejected = FRAGMENT_GRAPHQL.execute(input);

            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.NONE);
            ExecutionResult unrestricted = FRAGMENT_GRAPHQL.execute(input);

            assertSuccessfulResult(accepted);
            assertSingleValidationError(rejected, ValidationErrorType.MaxQueryDepthExceeded);
            assertSuccessfulResult(unrestricted);
            assertThat(unrestricted.<Object>getData()).isEqualTo(accepted.<Object>getData());
        } finally {
            QueryComplexityLimits.setDefaultLimits(saved);
        }
    }

    @ParameterizedTest(name = "customizing {0} preserves the two other JVM limits")
    @MethodSource("generalLimitOverrides")
    public void overridingOneLimitPreservesTheOtherJvmBudgets(ValidationErrorType relaxed,
                                                              ObjIntConsumer<QueryComplexityLimits.Builder> setter) {
        QueryComplexityLimits saved = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits defaults = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.maxDepth(2).maxMergedFieldCount(3).maxFieldOccurrences(4));
        try {
            QueryComplexityLimits.setDefaultLimits(defaults);
            QueryComplexityLimits.Builder builder = QueryComplexityLimits.newLimitsWithDefaults();
            setter.accept(builder, 123);
            QueryComplexityLimits limits = builder.build();
            ExecutionInput depth = fragmentRequest(DOCUMENTS.text("operations-inherit-jvm-defaults-and-jvm-none-query"), limits);
            ExecutionInput fields = fragmentRequest(DOCUMENTS.text("overriding-one-limit-preserves-the-other-jvm-budgets-query"), limits);
            ExecutionInput occurrences = fragmentRequest(DOCUMENTS.text("overriding-one-limit-preserves-the-other-jvm-budgets-query-2"), limits);

            ExecutionResult depthResponse = FRAGMENT_GRAPHQL.execute(depth);
            ExecutionResult fieldsResponse = FRAGMENT_GRAPHQL.execute(fields);
            ExecutionResult occurrencesResponse = FRAGMENT_GRAPHQL.execute(occurrences);

            assertLimitResponse(depthResponse, relaxed, ValidationErrorType.MaxQueryDepthExceeded);
            assertLimitResponse(fieldsResponse, relaxed, ValidationErrorType.MaxQueryMergedFieldCountExceeded);
            assertLimitResponse(occurrencesResponse, relaxed, ValidationErrorType.MaxQueryFieldOccurrencesExceeded);
        } finally {
            QueryComplexityLimits.setDefaultLimits(saved);
        }
    }

    @Test
    public void buildersInheritDisabledJvmLimitsUntilARequestOverridesOne() {
        QueryComplexityLimits saved = QueryComplexityLimits.getDefaultLimits();
        String query = DOCUMENTS.text("long-fragment-indirection-preserves-all-three-limits-query") + DOCUMENTS.text("builders-inherit-disabled-jvm-limits-until-a-request-overrides-one-query").repeat(10) + "name" + DOCUMENTS.text("builders-inherit-disabled-jvm-limits-until-a-request-overrides-one-query-2").repeat(10) + DOCUMENTS.text("builders-inherit-disabled-jvm-limits-until-a-request-overrides-one-query-3");
        try {
            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.NONE);
            QueryComplexityLimits unchanged = QueryComplexityLimits.newLimitsWithDefaults().build();
            QueryComplexityLimits limited = QueryComplexityLimits.newLimitsWithDefaults().maxDepth(10).build();
            ExecutionInput inherited = fragmentRequest(query, unchanged);
            ExecutionInput explicit = fragmentRequest(query, limited);

            ExecutionResult accepted = FRAGMENT_GRAPHQL.execute(inherited);
            ExecutionResult denied = FRAGMENT_GRAPHQL.execute(explicit);

            assertSuccessfulResult(accepted);
            assertSingleValidationError(denied, ValidationErrorType.MaxQueryDepthExceeded);
            assertThat(limited.getMaxMergedFieldCount()).isEqualTo(Integer.MAX_VALUE);
            assertThat(limited.getMaxFieldOccurrences()).isEqualTo(Integer.MAX_VALUE);
            assertThat(limited.isIntrospectionLimitsEnabled()).isFalse();
            assertThat(limited.getMaxIntrospectionMergedFieldCount()).isEqualTo(500);
            assertThat(limited.getMaxIntrospectionDepth()).isEqualTo(20);
        } finally {
            QueryComplexityLimits.setDefaultLimits(saved);
        }
    }

    @Test
    public void togglingIntrospectionEnablementKeepsTheConfiguredThresholds() {
        QueryComplexityLimits customized = QueryComplexityLimits.NONE.transform(builder -> builder
                .introspectionLimitsEnabled(true).maxIntrospectionMergedFieldCount(300).maxIntrospectionDepth(9));
        QueryComplexityLimits disabled = customized.transform(builder -> builder.introspectionLimitsEnabled(false));
        QueryComplexityLimits restored = disabled.transform(builder -> builder.introspectionLimitsEnabled(true));
        String wide = DOCUMENTS.text("introspection-levels-query-template").formatted(aliasedFields("name", 300));
        String deep = DOCUMENTS.text("introspection-levels-query-template").formatted(nestedTypeSelection(8));
        ExecutionInput disabledWidth = introspectionRequest(wide, null, disabled);
        ExecutionInput restoredWidth = introspectionRequest(wide, null, restored);
        ExecutionInput restoredDepth = introspectionRequest(deep, null, restored);

        ExecutionResult accepted = INTRO_GRAPHQL.execute(disabledWidth);
        ExecutionResult tooWide = INTRO_GRAPHQL.execute(restoredWidth);
        ExecutionResult tooDeep = INTRO_GRAPHQL.execute(restoredDepth);

        assertSuccessfulResult(accepted);
        assertBadFaith(tooWide, "maximum allowed 300");
        assertBadFaith(tooDeep, "maximum allowed depth 9");
        assertThat(disabled.getMaxIntrospectionMergedFieldCount()).isEqualTo(300);
        assertThat(disabled.getMaxIntrospectionDepth()).isEqualTo(9);
        assertThat(disabled.toString()).contains("introspectionLimitsEnabled=false", "maxIntrospectionMergedFieldCount=300",
                "maxIntrospectionDepth=9");
    }

    @Test
    public void buildersSnapshotIntrospectionBudgetsBeforeTheJvmDefaultChanges() {
        QueryComplexityLimits saved = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits original = QueryComplexityLimits.DEFAULT.transform(builder -> builder
                .maxDepth(30).maxMergedFieldCount(2000).maxFieldOccurrences(20000)
                .introspectionLimitsEnabled(false).maxIntrospectionMergedFieldCount(300).maxIntrospectionDepth(9));
        String query = DOCUMENTS.text("toggling-introspection-enablement-keeps-the-configured-thresholds-query") + aliasedFields("name", 300) + DOCUMENTS.text("builders-inherit-disabled-jvm-limits-until-a-request-overrides-one-query-3");
        try {
            QueryComplexityLimits.setDefaultLimits(original);
            QueryComplexityLimits.Builder snapshot = QueryComplexityLimits.newLimitsWithDefaults().maxDepth(10);
            QueryComplexityLimits initial = snapshot.build();
            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.DEFAULT);
            QueryComplexityLimits retained = snapshot.build();
            QueryComplexityLimits enabled = initial.transform(builder -> builder.introspectionLimitsEnabled(true));
            QueryComplexityLimits fresh = QueryComplexityLimits.newLimitsWithDefaults().build();
            ExecutionInput retainedRequest = introspectionRequest(query, null, retained);
            ExecutionInput enabledRequest = introspectionRequest(query, null, enabled);
            ExecutionInput freshRequest = introspectionRequest(query, null, fresh);

            ExecutionResult old = INTRO_GRAPHQL.execute(retainedRequest);
            ExecutionResult restricted = INTRO_GRAPHQL.execute(enabledRequest);
            ExecutionResult updated = INTRO_GRAPHQL.execute(freshRequest);

            assertSuccessfulResult(old);
            assertBadFaith(restricted, "maximum allowed 300");
            assertSuccessfulResult(updated);
            assertThat(retained.getMaxDepth()).isEqualTo(10);
            assertThat(retained.getMaxMergedFieldCount()).isEqualTo(2000);
            assertThat(retained.getMaxFieldOccurrences()).isEqualTo(20000);
            assertThat(retained.getMaxIntrospectionDepth()).isEqualTo(9);
            assertThat(fresh.isIntrospectionLimitsEnabled()).isTrue();
        } finally {
            QueryComplexityLimits.setDefaultLimits(saved);
        }
    }

    @ParameterizedTest(name = "customizing introspection {0}")
    @MethodSource("introspectionLimitOverrides")
    public void changingOneIntrospectionSettingPreservesOtherInheritedLimits(
            String setting, Consumer<QueryComplexityLimits.Builder> setter, boolean enabled, int fields, int depth) {
        QueryComplexityLimits saved = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits defaults = QueryComplexityLimits.DEFAULT.transform(builder ->
                builder.maxDepth(30).maxMergedFieldCount(2000).maxFieldOccurrences(20000)
                        .introspectionLimitsEnabled(false).maxIntrospectionMergedFieldCount(300).maxIntrospectionDepth(9));
        try {
            QueryComplexityLimits.setDefaultLimits(defaults);
            QueryComplexityLimits.Builder builder = QueryComplexityLimits.newLimitsWithDefaults();
            setter.accept(builder);
            QueryComplexityLimits limits = builder.build();
            ExecutionInput input = introspectionRequest(TWO_TYPE_LOOKUPS, null, limits);

            ExecutionResult result = INTRO_GRAPHQL.execute(input);

            assertIntrospectionEnablement(result, enabled);
            assertThat(limits.getMaxDepth()).isEqualTo(30);
            assertThat(limits.getMaxMergedFieldCount()).isEqualTo(2000);
            assertThat(limits.getMaxFieldOccurrences()).isEqualTo(20000);
            assertThat(limits.getMaxIntrospectionMergedFieldCount()).isEqualTo(fields);
            assertThat(limits.getMaxIntrospectionDepth()).isEqualTo(depth);
        } finally {
            QueryComplexityLimits.setDefaultLimits(saved);
        }
    }

    @ParameterizedTest(name = "general introspection limit {0}")
    @MethodSource("generalIntrospectionLimits")
    public void generalLimitsCanBeTighterThanTheIntrospectionSpecificLimits(String scenario, String query,
                                                                           QueryComplexityLimits limits, String detail) {
        ExecutionInput input = introspectionRequest(query, null, limits);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertBadFaith(result, detail);
    }

    // Introspection protections

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedIntrospectionRequests")
    public void acceptsIntrospectionWithinValidationLimits(String scenario, String query, String operationName,
                                                            QueryComplexityLimits limits) {
        ExecutionInput input = introspectionRequest(query, operationName, limits);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).isNotEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedIntrospectionRequests")
    public void rejectsIntrospectionOutsideValidationLimits(String scenario, String query, String operationName,
                                                            String detail) {
        ExecutionInput input = introspectionRequest(query, operationName, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertBadFaith(result, detail);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidIntrospectionSelections")
    public void reportsOrdinaryValidationErrorsInIntrospection(String scenario, String query, ValidationErrorType type) {
        ExecutionInput input = introspectionRequest(query, null, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertValidationErrorKind(result, type);
    }

    @ParameterizedTest(name = "root={0}, placement={1}")
    @MethodSource("validIntrospectionPlacements")
    public void mergesRootIntrospectionSelectionsThroughFragments(String field, String placement) {
        String query = introspectionPlacement(introspectionRoot(field, DOCUMENTS.text("merges-root-introspection-selections-through-fragments-query"), ""), placement);
        ExecutionInput input = introspectionRequest(query, null, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).containsKey(field);
    }

    @ParameterizedTest(name = "root={0}, placement={1}, limit={2}")
    @MethodSource("introspectionPlacementViolations")
    public void enforcesIntrospectionLimitsThroughFragments(String field, String placement, String protection) {
        int rootDepth = field.equals("__schema") ? 2 : 1;
        String selection = switch (protection) {
            case "merged field count" -> introspectionRoot(field, aliasedFields("name", 501 - rootDepth), "");
            case "depth" -> introspectionRoot(field, nestedTypeSelection(20 - rootDepth), "");
            case "restricted field" -> introspectionRoot(field, DOCUMENTS.text("enforces-introspection-limits-through-fragments-selection"), "");
            case "root aliases" -> introspectionRoot(field, "name", "a: ") + introspectionRoot(field, "name", "b: ");
            default -> throw new IllegalArgumentException(protection);
        };
        String detail = switch (protection) {
            case "merged field count" -> "501 merged fields";
            case "depth" -> "Query depth 21";
            case "restricted field" -> "__Type.fields";
            default -> "Query." + field;
        };
        ExecutionInput input = introspectionRequest(introspectionPlacement(selection, placement), null,
                QueryComplexityLimits.DEFAULT);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertBadFaith(result, detail);
    }

    @ParameterizedTest(name = "custom root field={0}")
    @MethodSource("customIntrospectionRootFields")
    public void restrictsAliasesOnCustomRootTypes(String field, String selection, String coordinate) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("restricts-aliases-on-custom-root-types-schema"),
                RuntimeWiring.newRuntimeWiring().build());
        String query = DOCUMENTS.text("restricts-aliases-on-custom-root-types-query").formatted(field, selection);
        ExecutionInput input = introspectionRequest(query, null, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = graphQL.execute(input);

        assertBadFaith(result, "Root." + coordinate);
    }

    @ParameterizedTest(name = "abstract selection={0}")
    @MethodSource("abstractIntrospectionSelections")
    public void usesValidationGroupsForMixedAbstractSelections(String selection, String fragments, int mergedCount) {
        String padding = aliasedFields("normalField", 500 - mergedCount);
        String query = DOCUMENTS.text("abstract-introspection-budget-query-template");
        ExecutionInput atLimit = introspectionRequest(query.formatted(padding, selection, "", fragments),
                null, QueryComplexityLimits.DEFAULT);
        ExecutionInput overLimit = introspectionRequest(query.formatted(padding, selection,
                DOCUMENTS.text("abstract-introspection-extra-selection"), fragments), null, QueryComplexityLimits.DEFAULT);

        ExecutionResult accepted = ABSTRACT_INTRO_GRAPHQL.execute(atLimit);
        ExecutionResult rejected = ABSTRACT_INTRO_GRAPHQL.execute(overLimit);

        assertSuccessfulResult(accepted);
        assertThat(accepted.<Map<String, Object>>getData()).containsKeys("__type", "n1");
        assertBadFaith(rejected, "501 merged fields");
    }

    @Test
    public void mergesConcreteAndInterfaceSelectionsOnTheQueryRoot() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Named", type -> type.typeResolver(environment -> environment.getSchema().getQueryType()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(
                DOCUMENTS.text("merges-concrete-and-interface-selections-on-the-query-root-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-concrete-and-interface-selections-on-the-query-root-query"))
                .root(Map.of("name", "root"))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__schema", Map.of("queryType", Map.of("name", "Query")), "name", "root"));
    }

    @Test
    public void preservesRestrictedCoordinatesWithDirectiveIntrospection() {
        GraphQLSchema schema = new IntrospectionWithDirectivesSupport().apply(INTRO_GRAPHQL.getGraphQLSchema());
        GraphQL graphQL = INTRO_GRAPHQL.transform(builder -> builder.schema(schema));
        ExecutionInput input = introspectionRequest(DOCUMENTS.text("preserves-restricted-coordinates-with-directive-introspection-query"),
                null, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = graphQL.execute(input);

        assertBadFaith(result, "__Type.fields");
    }

    @ParameterizedTest(name = "JVM enabled={0}, request enabled={1}")
    @MethodSource("introspectionEnablement")
    public void requestEnablementOverridesJvmDefault(boolean globalEnabled, boolean requestEnabled) {
        QueryComplexityLimits original = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits defaults = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.introspectionLimitsEnabled(globalEnabled));
        QueryComplexityLimits requestLimits = defaults.transform(builder -> builder.introspectionLimitsEnabled(requestEnabled));
        ExecutionInput explicit = introspectionRequest(TWO_TYPE_LOOKUPS, null, requestLimits);
        ExecutionInput inherited = ExecutionInput.newExecutionInput(TWO_TYPE_LOOKUPS).build();
        try {
            QueryComplexityLimits.setDefaultLimits(defaults);

            ExecutionResult overridden = INTRO_GRAPHQL.execute(explicit);
            ExecutionResult unchanged = INTRO_GRAPHQL.execute(inherited);

            assertIntrospectionEnablement(overridden, requestEnabled);
            assertIntrospectionEnablement(unchanged, globalEnabled);
            assertThat(QueryComplexityLimits.getDefaultLimits()).isSameAs(defaults);
        } finally {
            QueryComplexityLimits.setDefaultLimits(original);
        }
    }

    @ParameterizedTest(name = "JVM defaults disabled={0}")
    @ValueSource(booleans = {false, true})
    public void requestLimitsControlValidationUnderBothJvmDefaults(boolean disabledByDefault) {
        QueryComplexityLimits original = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits disabled = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.introspectionLimitsEnabled(false));
        QueryComplexityLimits occurrenceLimited = disabled.transform(builder -> builder.maxFieldOccurrences(1));
        ExecutionInput allowed = introspectionRequest(TWO_TYPE_LOOKUPS, null, disabled);
        ExecutionInput occurrenceRejected = introspectionRequest(TWO_TYPE_LOOKUPS, null, occurrenceLimited);
        ExecutionInput introspectionRejected = introspectionRequest(TWO_TYPE_LOOKUPS, null, QueryComplexityLimits.DEFAULT);
        try {
            QueryComplexityLimits.setDefaultLimits(disabledByDefault ? QueryComplexityLimits.NONE : QueryComplexityLimits.DEFAULT);

            ExecutionResult accepted = INTRO_GRAPHQL.execute(allowed);
            ExecutionResult occurrences = INTRO_GRAPHQL.execute(occurrenceRejected);
            ExecutionResult introspection = INTRO_GRAPHQL.execute(introspectionRejected);

            assertIntrospectionEnablement(accepted, false);
            assertSingleValidationError(occurrences, ValidationErrorType.MaxQueryFieldOccurrencesExceeded);
            assertBadFaith(introspection, "Query.__type");
        } finally {
            QueryComplexityLimits.setDefaultLimits(original);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("raisedIntrospectionLimits")
    public void introspectionCapsCanExceedTheirDefaults(String scenario, String query, QueryComplexityLimits allowed,
                                                        QueryComplexityLimits rejected, String detail) {
        ExecutionInput atLimit = introspectionRequest(query, null, allowed);
        ExecutionInput overLimit = introspectionRequest(query, null, rejected);

        ExecutionResult accepted = INTRO_GRAPHQL.execute(atLimit);
        ExecutionResult denied = INTRO_GRAPHQL.execute(overLimit);

        assertSuccessfulResult(accepted);
        assertThat(accepted.<Map<String, Object>>getData()).containsKey("__type");
        assertBadFaith(denied, detail);
    }

    @ParameterizedTest(name = "{0}, validation rules enabled={1}")
    @MethodSource("introspectionErrorRepresentations")
    public void introspectionErrorShapeIsIndependentOfValidationRules(String scenario, boolean rulesEnabled, String query,
                                                                    QueryComplexityLimits limits, String detail) {
        ExecutionInput input = introspectionRequest(query, null, limits)
                .transform(builder -> builder.graphQLContext(context -> context.put(INTERNAL_VALIDATION_PREDICATE_HINT,
                        (Predicate<OperationValidationRule>) rule -> rulesEnabled)));
        String expectedMessage = "This request is not asking for introspection in good faith - " + detail;

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(BadFaithIntrospectionError.class, error -> {
            assertThat(error.getMessage()).isEqualTo(expectedMessage);
            assertThat(error.getErrorType().toString()).isEqualTo("BadFaithIntrospection");
            assertThat(error.getLocations()).isNull();
            assertThat(error.toSpecification()).isEqualTo(Map.of(
                    "message", expectedMessage, "extensions", Map.of("classification", "BadFaithIntrospection")));
        });
    }

    @ParameterizedTest(name = "disabling introspection leaves {0} active")
    @MethodSource("generalLimitsWithIntrospectionDisabled")
    public void disablingIntrospectionKeepsGeneralLimits(ValidationErrorType errorType, QueryComplexityLimits limits) {
        ExecutionInput input = introspectionRequest(DOCUMENTS.text("disabling-introspection-keeps-general-limits-query"), null, limits);

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertSingleValidationError(result, errorType);
    }

    @Test
    public void introspectionCoordinateAndSizeLimitsCanBothBeDisabled() {
        String query = DOCUMENTS.text("introspection-coordinate-and-size-limits-can-both-be-disabled-query") + aliasedFields("name", 501) + nestedTypeSelection(21)
                + DOCUMENTS.text("introspection-coordinate-and-size-limits-can-both-be-disabled-query-2");
        QueryComplexityLimits original = QueryComplexityLimits.getDefaultLimits();
        ExecutionInput explicit = introspectionRequest(query, null, QueryComplexityLimits.NONE);
        ExecutionInput inherited = ExecutionInput.newExecutionInput(query).build();
        try {
            QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.NONE);

            ExecutionResult perRequest = INTRO_GRAPHQL.execute(explicit);
            ExecutionResult global = INTRO_GRAPHQL.execute(inherited);

            assertSuccessfulResult(perRequest);
            assertSuccessfulResult(global);
            assertThat(global.<Map<String, Object>>getData()).containsKeys("a", "b");
            assertThat(perRequest.<Object>getData()).isEqualTo(global.<Object>getData());
        } finally {
            QueryComplexityLimits.setDefaultLimits(original);
        }
    }

    @Test
    public void occurrenceErrorsRemainOrdinaryValidationErrorsWithIntrospectionEnabled() {
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxFieldOccurrences(3));
        ExecutionInput input = introspectionRequest(DOCUMENTS.text("occurrence-errors-remain-ordinary-validation-errors-with-introspection-enabled-query"), null, limits)
                .transform(builder -> builder.graphQLContext(context -> context.put(INTERNAL_VALIDATION_PREDICATE_HINT,
                        (Predicate<OperationValidationRule>) rule -> false)));

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        assertSingleValidationError(result, ValidationErrorType.MaxQueryFieldOccurrencesExceeded);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validationRulePredicates")
    public void introspectionProtectionsAreIndependentOfRuleSelection(String scenario, String query,
                                                                     Predicate<OperationValidationRule> rules,
                                                                     QueryComplexityLimits limits, boolean rejected) {
        ExecutionInput input = introspectionRequest(query, null, limits)
                .transform(builder -> builder.graphQLContext(context -> context.put(INTERNAL_VALIDATION_PREDICATE_HINT, rules)));

        ExecutionResult result = INTRO_GRAPHQL.execute(input);

        if (rejected) {
            assertBadFaith(result, "__Type.fields");
            return;
        }
        assertSuccessfulResult(result);
    }

    @Test
    public void jvmDefaultCanDisableIntrospectionProtections() {
        QueryComplexityLimits original = QueryComplexityLimits.getDefaultLimits();
        QueryComplexityLimits disabled = QueryComplexityLimits.DEFAULT.transform(
                builder -> builder.introspectionLimitsEnabled(false));
        ExecutionInput input = ExecutionInput.newExecutionInput(RESTRICTED_INTROSPECTION).build();
        try {
            QueryComplexityLimits.setDefaultLimits(disabled);

            ExecutionResult result = INTRO_GRAPHQL.execute(input);

            assertSuccessfulResult(result);
            assertThat(result.<Map<String, Object>>getData()).containsKey("__schema");
        } finally {
            QueryComplexityLimits.setDefaultLimits(original);
        }
    }

    @Test
    public void introspectionRejectionPreventsBusinessFetches() {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("normalField", environment -> fetches.incrementAndGet()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(INTRO_SCHEMA, wiring);
        ExecutionInput input = introspectionRequest(RESTRICTED_INTROSPECTION.replaceFirst("\\{", DOCUMENTS.text("introspection-rejection-prevents-business-fetches-query")),
                null, QueryComplexityLimits.DEFAULT);

        ExecutionResult result = graphQL.execute(input);

        assertBadFaith(result, "__Type.fields");
        assertThat(result.<Object>getData()).isNull();
        assertThat(fetches).hasValue(0);
    }

    // Validation instrumentation

    @ParameterizedTest(name = "{0}")
    @MethodSource("instrumentedValidationErrors")
    public void validationInstrumentationRejectsTheRequestBeforeFetching(
            String scenario, String sdl, String query, Instrumentation instrumentation, String errorMessage) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(sdl, instrumentation);
        ExecutionInput input = instrumentedRequest(query, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).as("%s", scenario).isEqualTo(errorMessage);
        assertThat(fetches).hasValue(0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("instrumentedGraphQLValidationErrors")
    public void validationInstrumentationKeepsTheOriginalRequestRejection(
            String scenario, String query, Instrumentation instrumentation, String errorMessage) {
        AtomicInteger fetches = new AtomicInteger();
        String sdl = DOCUMENTS.text("validation-instrumentation-keeps-the-original-request-rejection-schema");
        GraphQL graphQL = instrumentedGraphQL(sdl, instrumentation);
        ExecutionInput input = instrumentedRequest(query, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).asString().as("%s", scenario).contains(errorMessage);
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void fieldComplexityCalculatorReceivesTheAccumulatedChildCost() {
        Map<String, Integer> costs = new LinkedHashMap<>();
        MaxQueryComplexityInstrumentation instrumentation = new MaxQueryComplexityInstrumentation(5, (environment, childCost) -> {
            String field = environment.getField().getName();
            costs.put(field, childCost);
            return field.equals("scalar") ? 10 : 20;
        });
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(ANALYSIS_SCHEMA, instrumentation);
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("field-complexity-calculator-receives-the-accumulated-child-cost-query"), fetches);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactly("maximum query complexity exceeded 20 > 5");
        assertThat(costs).containsExactlyInAnyOrderEntriesOf(Map.of("scalar", 0, "foo", 10));
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void complexityCallbackSeesBothStagesAndCanAllowTheOperation() {
        AtomicReference<QueryComplexityInfo> observed = new AtomicReference<>();
        MaxQueryComplexityInstrumentation instrumentation = new MaxQueryComplexityInstrumentation(10, info -> {
            observed.set(info);
            return false;
        });
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(ANALYSIS_SCHEMA, instrumentation);
        ExecutionInput input = instrumentedRequest(COMPLEXITY_QUERY, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).containsKeys("f1", "f2");
        assertThat(fetches.get()).isGreaterThan(0);
        assertThat(observed.get()).isNotNull().satisfies(info -> {
            assertThat(info.getComplexity()).isEqualTo(11);
            assertThat(info.getInstrumentationValidationParameters()).isNotNull();
            assertThat(info.getInstrumentationExecuteOperationParameters()).isNotNull();
        });
    }

    @Test
    public void queryDepthEqualToTheLimitIsAccepted() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(ANALYSIS_SCHEMA, new MaxQueryDepthInstrumentation(7));
        ExecutionInput input = instrumentedRequest(DEPTH_QUERY, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Object>>getData()).containsKeys("f1", "f2");
        assertThat(fetches.get()).isGreaterThan(0);
    }

    @Test
    public void depthCallbackCanAllowARequestThatExceedsItsLimit() {
        AtomicInteger observed = new AtomicInteger();
        MaxQueryDepthInstrumentation instrumentation = new MaxQueryDepthInstrumentation(6, info -> {
            observed.set(info.getDepth());
            return false;
        });
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(ANALYSIS_SCHEMA, instrumentation);
        ExecutionInput input = instrumentedRequest(DEPTH_QUERY, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(observed).hasValue(7);
        assertThat(fetches.get()).isGreaterThan(0);
    }

    @Test
    public void nullVariableCoercionErrorIsReturnedWithDepthInstrumentationInstalled() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(DOCUMENTS.text("null-variable-coercion-error-is-returned-with-depth-instrumentation-installed-schema"), new MaxQueryDepthInstrumentation(6));
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("null-variable-coercion-error-is-returned-with-depth-instrumentation-installed-query"), fetches)
                .transform(builder -> builder.variables(singletonMap("var", null)));

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).asString().contains("Variable 'var'");
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void fieldValidationSeesArgumentValuesAndParentPathsBeforeFetching() {
        AtomicReference<FieldValidationEnvironment> observed = new AtomicReference<>();
        AtomicInteger fetches = new AtomicInteger();
        FieldValidationInstrumentation instrumentation = new FieldValidationInstrumentation(environment -> {
            observed.set(environment);
            return List.of(environment.mkError("Rejected arguments", fieldAt(environment, "/field1")));
        });
        GraphQL graphQL = instrumentedGraphQL(FIELD_VALIDATION_SCHEMA, instrumentation);
        ExecutionInput input = instrumentedRequest(FIELD_VALIDATION_QUERY, fetches)
                .transform(builder -> builder.variables(fieldValidationVariables("fmt1Value")));

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo("Rejected arguments");
            assertThat(error.getPath()).containsExactly("field1");
            assertThat(error.getLocations()).hasSize(1);
        });
        assertThat(observed.get()).isNotNull().satisfies(ValidationContractTest::assertFieldValidationArguments);
    }

    @Test
    public void fieldValidationRulesRunForExistingPathsInRegistrationOrder() {
        SimpleFieldValidation rules = new SimpleFieldValidation()
                .addRule(ResultPath.parse("/field1"), (field, env) -> Stream.of(env.mkError("First", field)).findFirst())
                .addRule(ResultPath.parse("/field1/informationLink/informationLink/informationString"),
                        (field, env) -> Stream.of(env.mkError("Second", field)).findFirst())
                .addRule(ResultPath.parse("/does/not/exist"), (field, env) -> Stream.of(env.mkError("Absent", field)).findFirst());
        GraphQL graphQL = instrumentedGraphQL(FIELD_VALIDATION_SCHEMA, new FieldValidationInstrumentation(rules));
        AtomicInteger fetches = new AtomicInteger();
        ExecutionInput input = instrumentedRequest(FIELD_VALIDATION_QUERY, fetches)
                .transform(builder -> builder.variables(fieldValidationVariables("fmt1Value")));

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("First", "Second");
        assertThat(result.getErrors()).first().satisfies(error -> {
            assertThat(error.getPath()).containsExactly("field1");
            assertThat(error.getLocations()).hasSize(1);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fieldValidationSelections")
    public void fieldValidationDistinguishesRepeatedAndAliasedSelections(
            String scenario, String selection, String fragments, boolean conflict, List<String> invalidArguments) {
        SimpleFieldValidation rules = new SimpleFieldValidation()
                .addRule(ResultPath.parse("/field1/informationString"), (field, env) -> Stream.of(field)
                        .filter(candidate -> !"ok".equals(candidate.<String>getArgumentValue("fmt1")))
                        .map(candidate -> env.mkError("Rejected: " + candidate.<String>getArgumentValue("fmt1"), candidate))
                        .findFirst());
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(FIELD_VALIDATION_SCHEMA, new FieldValidationInstrumentation(rules));
        String query = DOCUMENTS.text("field-validation-distinguishes-repeated-and-aliased-selections-query") + selection + DOCUMENTS.text("field-validation-distinguishes-repeated-and-aliased-selections-query-2") + fragments;
        ExecutionInput input = instrumentedRequest(query, fetches).transform(builder -> builder
                .variables(Map.of("fmt1Var", "ok"))
                .graphQLContext(context -> context.put(INTERNAL_VALIDATION_PREDICATE_HINT,
                        (Predicate<OperationValidationRule>) rule -> !conflict ||
                                rule != OperationValidationRule.OVERLAPPING_FIELDS_CAN_BE_MERGED)));

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactlyElementsOf(invalidArguments.stream().map(value -> "Rejected: " + value).toList());
    }

    @Test
    public void fieldValidationReturnsTheExactErrorsFromItsCallback() {
        FieldValidationInstrumentation instrumentation = new FieldValidationInstrumentation(environment ->
                List.of(environment.mkError("I was called"), environment.mkError("I made 2 errors")));
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(FIELD_VALIDATION_SCHEMA, instrumentation);
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("field-validation-returns-the-exact-errors-from-its-callback-query"), fetches);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("I was called", "I made 2 errors");
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void fieldValidationWorksInsideChainedInstrumentation() {
        AtomicInteger validations = new AtomicInteger();
        FieldValidationInstrumentation validation = new FieldValidationInstrumentation(environment -> {
            validations.incrementAndGet();
            return List.of();
        });
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(FIELD_VALIDATION_SCHEMA, new ChainedInstrumentation(List.of(validation)));
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("field-validation-returns-the-exact-errors-from-its-callback-query"), fetches);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field2", "field2"));
        assertThat(validations).hasValue(1);
        assertThat(fetches).hasValue(1);
    }

    // Validation of directive locations and repeatability

    @Test
    public void validVariableDirectiveIsRetainedInTheExecutableDocument() {
        ValidationCapture capture = new ValidationCapture();
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(VARIABLE_DIRECTIVE_SCHEMA, capture);
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("valid-variable-directive-is-retained-in-the-executable-document-query"), fetches).transform(builder -> builder.variables(Map.of("arg", "value")));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "f", "f2", "f2"));
        assertThat(fetches).hasValue(2);
        assertThat(capture.getErrors()).isEmpty();
        OperationDefinition operation = capture.getDocument().getDefinitionsOfType(OperationDefinition.class).get(0);
        assertThat(operation.getVariableDefinitions()).singleElement().satisfies(variable ->
                assertThat(variable.getDirectives()).singleElement().satisfies(directive -> {
                    assertThat(directive.getName()).isEqualTo("variableDirective");
                    assertThat(directive.getArguments()).singleElement().satisfies(argument -> {
                        assertThat(argument.getName()).isEqualTo("dirArg");
                        assertThat(argument.getValue()).isInstanceOfSatisfying(StringValue.class,
                                literal -> assertThat(literal.getValue()).isEqualTo("directive_arg_value"));
                    });
                }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDirectivePlacements")
    public void rejectsInvalidDirectiveLocations(String scenario, String query, String expectedMessage) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();
        GraphQL graphQL = ContractSchema.graphQL(VARIABLE_DIRECTIVE_SCHEMA, wiring);
        ExecutionInput input = instrumentedRequest(query, fetches);

        ExecutionResult result = graphQL.execute(input);

        assertSingleValidationError(result, ValidationErrorType.MisplacedDirective);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(expectedMessage);
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void repeatableAndNonRepeatableDirectivesAreValidatedPerField() {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();
        GraphQL graphQL = ContractSchema.graphQL(REPEATABLE_DIRECTIVE_SCHEMA, wiring);
        ExecutionInput valid = instrumentedRequest(DOCUMENTS.text("repeatable-and-non-repeatable-directives-are-validated-per-field-query"), fetches);
        ExecutionInput invalid = instrumentedRequest(DOCUMENTS.text("repeatable-and-non-repeatable-directives-are-validated-per-field-query-2"), fetches);

        ExecutionResult allowed = graphQL.execute(valid);
        ExecutionResult rejected = graphQL.execute(invalid);

        assertSuccessfulData(allowed, Map.of("f1", "namedField", "f2", "namedField", "f3", "namedField"));
        assertSingleValidationError(rejected, ValidationErrorType.DuplicateDirectiveName);
        assertThat(rejected.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(
                "Validation error (DuplicateDirectiveName@[namedField]) : Non repeatable directives must be uniquely named within a location. "
                        + "The directive 'nonRepeatableDirective' used on a 'Field' is not unique");
        assertThat(fetches).hasValue(3);
    }

    @Test
    public void fetchersReceiveTheArgumentsOfValidatedRepeatableDirectivesInOrder() {
        AtomicReference<List<String>> arguments = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("namedField", env -> {
            List<String> values = env.getQueryDirectives().getImmediateAppliedDirective("repeatableDirective").stream()
                    .map(directive -> directive.getArgument("arg").<String>getValue()).toList();
            arguments.set(values);
            return "accepted";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(REPEATABLE_DIRECTIVE_SCHEMA, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetchers-receive-the-arguments-of-validated-repeatable-directives-in-order-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("namedField", "accepted"));
        assertThat(arguments.get()).containsExactly("value1", "value2");
    }

    @ParameterizedTest(name = "abort during validation={0}")
    @ValueSource(booleans = {true, false})
    public void resultInstrumentationStillRunsAfterAnAbort(boolean early) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(DOCUMENTS.text("result-instrumentation-still-runs-after-an-abort-schema"),
                new AbortWithExtensionsInstrumentation(early));
        ExecutionInput input = instrumentedRequest(DOCUMENTS.text("result-instrumentation-still-runs-after-an-abort-query"), fetches);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(early ? "early" : "later");
        assertThat(result.getExtensions()).isEqualTo(Map.of("extra", "extensions"));
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void validationMessagesUseTheRequestLocaleOrTheJvmDefault() {
        String sdl = DOCUMENTS.text("validation-messages-use-the-request-locale-or-the-jvm-default-schema");
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = instrumentedGraphQL(sdl, SimplePerformantInstrumentation.INSTANCE);
        String query = DOCUMENTS.text("validation-messages-use-the-request-locale-or-the-jvm-default-query");
        ExecutionInput india = instrumentedRequest(query, fetches).transform(builder -> builder.locale(Locale.forLanguageTag("en-IN")));
        ExecutionInput germany = instrumentedRequest(query, fetches).transform(builder -> builder.locale(Locale.GERMANY));
        Locale saved = Locale.getDefault();
        Locale savedDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        Locale savedFormat = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.ENGLISH);
            ExecutionInput jvmLocale = instrumentedRequest(query, fetches).transform(builder -> builder.locale(Locale.getDefault()));
            ExecutionInput inherited = instrumentedRequest(query, fetches);

            ExecutionResult englishIndia = graphQL.execute(india);
            ExecutionResult german = graphQL.execute(germany);
            ExecutionResult explicitDefault = graphQL.execute(jvmLocale);
            ExecutionResult inheritedDefault = graphQL.execute(inherited);

            String english = "Validation error (SubselectionRequired@[field]) : Subselection required for type 'Subselection' of field 'field'";
            String germanMessage = "Validierungsfehler (SubselectionRequired@[field]) : Unterauswahl erforderlich für Typ 'Subselection' des Feldes 'field'";
            assertLocalizedValidationMessage(englishIndia, english);
            assertLocalizedValidationMessage(german, germanMessage);
            assertLocalizedValidationMessage(explicitDefault, english);
            assertLocalizedValidationMessage(inheritedDefault, english);
            assertThat(fetches).hasValue(0);
        } finally {
            Locale.setDefault(saved);
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay);
            Locale.setDefault(Locale.Category.FORMAT, savedFormat);
        }
    }

    // Parameter sources


    private static Stream<Arguments> validationCases() {
        return VALIDATION_CASE_FILES.stream()
                .flatMap(filename -> ContractFixture.read(VALIDATION_FIXTURES + filename).rows("cases"))
                .map(row -> arguments(row.text("label"), row));
    }

    private static Stream<Arguments> parseAndValidationOutcomes() {
        return Stream.of(
                arguments("ParseAndValidateTest / valid basic document", DOCUMENTS.text("parse-and-validation-outcomes-query"), "hi"),
                arguments("ParseAndValidateTest / invalid basic document", DOCUMENTS.text("parse-and-validation-outcomes-query-2"), "syntax"),
                arguments("ParseAndValidateTest / valid syntax and validation", DOCUMENTS.text("parse-and-validation-outcomes-query-3"), "hero"),
                arguments("ParseAndValidateTest / valid syntax and invalid semantics", DOCUMENTS.text("parse-and-validation-outcomes-query-4"), "subselection"),
                arguments("ParseAndValidateTest / invalid syntax stops before validation", DOCUMENTS.text("parse-and-validation-outcomes-query-5"), "syntax"));
    }

    private static Stream<Arguments> longRootFragmentSelections() {
        return Stream.of(
                arguments(named("query-node", "query"), "Query", DOCUMENTS.text("long-root-fragment-selections-selection"), null),
                arguments(named("query-introspection", "query"), "Query", DOCUMENTS.text("long-root-fragment-selections-selection-2"), null),
                arguments(named("subscription-single-root", "subscription"), "Subscription", DOCUMENTS.text("long-root-fragment-selections-selection-3"), null),
                arguments(named("subscription-two-roots", "subscription"), "Subscription", DOCUMENTS.text("long-root-fragment-selections-selection-4"),
                        ValidationErrorType.SubscriptionMultipleRootFields));
    }

    private static Stream<Arguments> longFragmentComplexities() {
        return Stream.of(
                arguments(DOCUMENTS.text("long-fragment-complexities-selection"), 2, 2, 2),
                arguments(DOCUMENTS.text("long-fragment-complexities-selection-2"), 2, 3, 2),
                arguments(DOCUMENTS.text("long-fragment-complexities-selection-3"), 4, 4, 3),
                arguments(DOCUMENTS.text("long-fragment-complexities-selection-4"), 4, 5, 3));
    }

    private static Stream<Arguments> brokenFragmentSpreads() {
        return Stream.of(arguments(DOCUMENTS.text("broken-fragment-spreads-spread"), ValidationErrorType.UndefinedFragment),
                arguments(DOCUMENTS.text("broken-fragment-spreads-spread-2"), ValidationErrorType.FragmentCycle));
    }

    private static Stream<Arguments> invalidChainEndings() {
        return Stream.of(
                arguments(DOCUMENTS.text("long-fragment-complexities-selection"), ValidationErrorType.FragmentCycle, 2),
                arguments(DOCUMENTS.text("invalid-chain-endings-spread"), ValidationErrorType.UndefinedFragment, 1),
                arguments("unknown", ValidationErrorType.FieldUndefined, 1));
    }

    private static Stream<Arguments> validationBoundaries() {
        return Stream.of(
                validationBoundary("merged fields", QueryComplexityLimits.Builder::maxMergedFieldCount, 4311,
                        ValidationErrorType.MaxQueryMergedFieldCountExceeded),
                validationBoundary("field occurrences", QueryComplexityLimits.Builder::maxFieldOccurrences, 91_515,
                        ValidationErrorType.MaxQueryFieldOccurrencesExceeded),
                validationBoundary("selection depth", QueryComplexityLimits.Builder::maxDepth, 15,
                        ValidationErrorType.MaxQueryDepthExceeded));
    }

    private static Stream<Arguments> parserBoundaries() {
        return Stream.of(
                parserBoundary("tokens", ParserOptions.Builder::maxTokens, 22_480),
                parserBoundary("whitespace tokens", ParserOptions.Builder::maxWhitespaceTokens, 7414),
                parserBoundary("characters", ParserOptions.Builder::maxCharacters, 194_881),
                parserBoundary("rule depth", ParserOptions.Builder::maxRuleDepth, 47),
                parserBoundary("numeric literal length", ParserOptions.Builder::maxNumericLiteralCharacters, 5));
    }

    private static Stream<Arguments> generalLimitOverrides() {
        return Stream.of(
                arguments(ValidationErrorType.MaxQueryDepthExceeded,
                        (ObjIntConsumer<QueryComplexityLimits.Builder>) QueryComplexityLimits.Builder::maxDepth),
                arguments(ValidationErrorType.MaxQueryMergedFieldCountExceeded,
                        (ObjIntConsumer<QueryComplexityLimits.Builder>) QueryComplexityLimits.Builder::maxMergedFieldCount),
                arguments(ValidationErrorType.MaxQueryFieldOccurrencesExceeded,
                        (ObjIntConsumer<QueryComplexityLimits.Builder>) QueryComplexityLimits.Builder::maxFieldOccurrences));
    }

    private static Stream<Arguments> introspectionLimitOverrides() {
        return Stream.of(
                arguments("enablement", (Consumer<QueryComplexityLimits.Builder>) builder -> builder.introspectionLimitsEnabled(true),
                        true, 300, 9),
                arguments("merged fields", (Consumer<QueryComplexityLimits.Builder>) builder -> builder.maxIntrospectionMergedFieldCount(123),
                        false, 123, 9),
                arguments("depth", (Consumer<QueryComplexityLimits.Builder>) builder -> builder.maxIntrospectionDepth(123),
                        false, 300, 123));
    }

    private static Stream<Arguments> generalIntrospectionLimits() {
        return Stream.of(
                arguments("merged field count", DOCUMENTS.text("general-introspection-limits-query"),
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxMergedFieldCount(2)), "maximum allowed 2"),
                arguments("depth", DOCUMENTS.text("general-introspection-limits-query-2"),
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxDepth(2)), "maximum allowed depth 2"));
    }

    private static Stream<Arguments> acceptedIntrospectionRequests() {
        String normal = DOCUMENTS.text("accepted-introspection-requests-query-template").formatted(nestedSelection("child", 22));
        String intro = DOCUMENTS.text("accepted-introspection-requests-query-2");
        return Stream.of(
                acceptedIntrospection("standard introspection query", DOCUMENTS.text("standard-introspection-query")),
                arguments("standard introspection with custom general limits", DOCUMENTS.text("standard-introspection-query"), null,
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxMergedFieldCount(200).maxDepth(15))),
                acceptedIntrospection("merge fields at one response position",
                        DOCUMENTS.text("accepted-introspection-requests-query-3")),
                acceptedIntrospection("repeat a fragment at one response position", DOCUMENTS.text("accepted-introspection-requests-query-4")),
                acceptedIntrospection("merge nested and sibling fragments", DOCUMENTS.text("accepted-introspection-requests-query-5")),
                acceptedIntrospection("merge introspection root with a spread", DOCUMENTS.text("accepted-introspection-requests-query-6")),
                acceptedIntrospection("duplicate scalar selections merge",
                        DOCUMENTS.text("inspection-fields-adjacent-braces-query-template").formatted("name ".repeat(510))),
                acceptedIntrospection("merge duplicate leaves at both response positions", DOCUMENTS.text("accepted-introspection-requests-query-8")),
                acceptedIntrospection("allow repeated cached subtree within the merged field limit", cachedTypeFields(248)),
                acceptedIntrospection("allow exactly 500 merged fields",
                        DOCUMENTS.text("inspection-fields-adjacent-braces-query-template").formatted(aliasedFields("name", 498))),
                acceptedIntrospection("allow exactly 20 levels",
                        DOCUMENTS.text("introspection-levels-query-template").formatted(nestedTypeSelection(18))),
                acceptedIntrospection("ordinary query uses the general depth limit", normal),
                arguments("introspection followed by an ordinary query", intro + normal, "Normal", QueryComplexityLimits.DEFAULT),
                arguments("ordinary query followed by introspection", normal + intro, "Normal", QueryComplexityLimits.DEFAULT),
                acceptedIntrospection("ordinary selection may exceed 500 merged fields",
                        DOCUMENTS.text("accepted-introspection-requests-query-9-template").formatted(aliasedFields("normalField", 501))),
                arguments("use merged fields for general introspection limit 5", DOCUMENTS.text("general-introspection-limits-query"),
                        null, QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxMergedFieldCount(5))),
                arguments("use merged fields for general introspection limit 3", DOCUMENTS.text("general-introspection-limits-query"),
                        null, QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxMergedFieldCount(3))),
                arguments("shared fragment within budget with normal operation first", mixedIntrospection(248, true),
                        "Intro", QueryComplexityLimits.DEFAULT),
                arguments("shared fragment within budget with introspection first", mixedIntrospection(248, false),
                        "Intro", QueryComplexityLimits.DEFAULT),
                arguments("shared introspection fragments are counted per operation", sharedIntrospection(""),
                        "Second", QueryComplexityLimits.DEFAULT),
                acceptedIntrospection("request disables restricted coordinates", RESTRICTED_INTROSPECTION,
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.introspectionLimitsEnabled(false))),
                acceptedIntrospection("ordinary fields and typename ignore introspection-only limits",
                        DOCUMENTS.text("accepted-introspection-requests-query-10"), QueryComplexityLimits.DEFAULT.transform(
                                builder -> builder.maxIntrospectionMergedFieldCount(1).maxIntrospectionDepth(1))));
    }

    private static Stream<Arguments> rejectedIntrospectionRequests() {
        Stream<Arguments> fixed = Stream.of(
                rejectedIntrospection("repeated field and type traversal", RESTRICTED_INTROSPECTION, "__Type.fields"),
                rejectedIntrospection("repeated interfaces", DOCUMENTS.text("rejected-introspection-requests-query"), "__Type.interfaces"),
                rejectedIntrospection("repeated input fields", DOCUMENTS.text("rejected-introspection-requests-query-2"), "__Type.inputFields"),
                rejectedIntrospection("repeated possible types", DOCUMENTS.text("rejected-introspection-requests-query-3"), "__Type.possibleTypes"),
                rejectedIntrospection("repeated fields through argument type", DOCUMENTS.text("rejected-introspection-requests-query-4"), "__Type.fields"),
                rejectedIntrospection("repeated fields through field type", DOCUMENTS.text("rejected-introspection-requests-query-5"), "__Type.fields"),
                rejectedIntrospection("root __type plus alias", DOCUMENTS.text("rejected-introspection-requests-query-6"), "Query.__type"),
                rejectedIntrospection("two aliased __type selections", TWO_TYPE_LOOKUPS, "Query.__type"),
                rejectedIntrospection("root __schema plus alias", DOCUMENTS.text("rejected-introspection-requests-query-7"), "Query.__schema"),
                rejectedIntrospection("two aliased __schema selections", DOCUMENTS.text("rejected-introspection-requests-query-8"), "Query.__schema"),
                rejectedIntrospection("inline fragment hides repeated introspection", DOCUMENTS.text("rejected-introspection-requests-query-9-template").formatted(RESTRICTED_INTROSPECTION), "__Type.fields"),
                rejectedIntrospection("named fragment hides repeated introspection", DOCUMENTS.text("rejected-introspection-requests-query-10") + RESTRICTED_INTROSPECTION, "__Type.fields"),
                rejectedIntrospection("wide introspection via named fragment",
                        DOCUMENTS.text("nested-introspection-fragment-query-template").formatted(aliasedFields("name", 510)), "too big"),
                rejectedIntrospection("deep introspection via named fragment",
                        DOCUMENTS.text("nested-introspection-fragment-query-template").formatted(nestedTypeSelection(25)), "too big"),
                rejectedIntrospection("wide root introspection",
                        DOCUMENTS.text("inspection-fields-query-template").formatted(aliasedFields("name", 510)), "too big"),
                rejectedIntrospection("deep root introspection",
                        DOCUMENTS.text("inspection-fields-query-template").formatted(nestedTypeSelection(20)), "too big"),
                rejectedIntrospection("reused cached subtree counts at both positions", cachedTypeFields(249), "merged fields"),
                rejectedIntrospection("reject 501 merged fields",
                        DOCUMENTS.text("inspection-fields-query-template").formatted(aliasedFields("name", 499)), "501 merged fields"),
                rejectedIntrospection("reject 21 levels", DOCUMENTS.text("introspection-levels-query-template").formatted(nestedTypeSelection(19)), "Query depth 21"),
                rejectedIntrospection("cached fragment can exceed depth at a second position", DOCUMENTS.text("rejected-introspection-requests-query-12").formatted(nestedTypeSelection(17)), "Query depth 21"),
                rejectedIntrospection("count a restricted field with skip true",
                        DOCUMENTS.text("rejected-introspection-requests-query-13"), "__Type.fields"),
                rejectedIntrospection("count a restricted field with include false",
                        DOCUMENTS.text("rejected-introspection-requests-query-14"), "__Type.fields"),
                rejectedIntrospection("validation counts selections before variables are supplied", DOCUMENTS.text("rejected-introspection-requests-query-15"), "__Type.fields"),
                rejectedIntrospection("count skipped fragments at another response position", DOCUMENTS.text("rejected-introspection-requests-query-16"), "__Type.fields"),
                rejectedIntrospection("count business fields in the introspection budget",
                        DOCUMENTS.text("rejected-introspection-requests-query-17-template").formatted(aliasedFields("normalField", 498)), "501 merged fields"),
                rejectedIntrospection("count business depth in mixed operations",
                        DOCUMENTS.text("rejected-introspection-requests-query-18-template").formatted(nestedSelection("child", 20)),
                        "maximum allowed depth 20"),
                arguments("shared fragment exceeds limit with normal operation first", mixedIntrospection(249, true), "Intro", "merged fields"),
                arguments("shared fragment exceeds limit with introspection first", mixedIntrospection(249, false), "Intro", "merged fields"),
                arguments("shared fragment counts separately in the second operation",
                        sharedIntrospection(DOCUMENTS.text("rejected-introspection-requests-selection")), "First", "Query.__schema"));
        Stream<Arguments> recursive = IntStream.of(2, 10, 15, 20, 25, 50, 100)
                .mapToObj(depth -> rejectedIntrospection("recursive introspection fragments at depth " + depth,
                        recursiveIntrospection(depth), "This request is not asking for introspection in good faith"));
        Stream<Arguments> cachedCoordinates = Stream.of("fields", "inputFields", "interfaces", "possibleTypes")
                .map(field -> rejectedIntrospection("cached restricted coordinate " + field, DOCUMENTS.text("rejected-introspection-requests-query-19").formatted(field), "__Type." + field));
        return Stream.concat(Stream.concat(fixed, recursive), cachedCoordinates);
    }

    private static Stream<Arguments> invalidIntrospectionSelections() {
        return Stream.of(
                arguments("unknown introspection field", DOCUMENTS.text("invalid-introspection-selections-query"), ValidationErrorType.FieldUndefined),
                arguments("unknown introspection fragment", DOCUMENTS.text("invalid-introspection-selections-query-2"), ValidationErrorType.UndefinedFragment),
                arguments("introspection fragment cycle", DOCUMENTS.text("invalid-introspection-selections-query-3"), ValidationErrorType.FragmentCycle),
                arguments("scalar with a subselection", DOCUMENTS.text("invalid-introspection-selections-query-4"),
                        ValidationErrorType.SubselectionNotAllowed),
                arguments("inapplicable introspection fragment", DOCUMENTS.text("invalid-introspection-selections-query-5"),
                        ValidationErrorType.InvalidFragmentType),
                arguments("same response name for name and kind", DOCUMENTS.text("invalid-introspection-selections-query-6"),
                        ValidationErrorType.FieldsConflict),
                arguments("same response name for name and description", DOCUMENTS.text("invalid-introspection-selections-query-7"),
                        ValidationErrorType.FieldsConflict));
    }

    private static Stream<Arguments> validIntrospectionPlacements() {
        return Stream.of("__schema", "__type").flatMap(field ->
                Stream.of("inline", "named chain", "shared fragments").map(placement -> arguments(field, placement)));
    }

    private static Stream<Arguments> introspectionPlacementViolations() {
        return Stream.of("__schema", "__type").flatMap(field -> Stream.of("inline", "named chain", "shared fragments")
                .flatMap(placement -> Stream.of("merged field count", "depth", "restricted field", "root aliases")
                        .map(protection -> arguments(field, placement, protection))));
    }

    private static Stream<Arguments> customIntrospectionRootFields() {
        return Stream.of(arguments("__schema", DOCUMENTS.text("custom-introspection-root-fields-selection"), "__schema"),
                arguments(DOCUMENTS.text("custom-introspection-root-fields-selection-2"), "name", "__type"));
    }

    private static Stream<Arguments> abstractIntrospectionSelections() {
        return Stream.of(
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection"), "", 4),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-2"), "", 4),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-3"), "", 5),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-4"), "", 5),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-5"), "", 4),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-6"), DOCUMENTS.text("abstract-introspection-selections-query"), 4),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-7"), "", 6),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-8"), "", 6),
                arguments(DOCUMENTS.text("abstract-introspection-selections-selection-9"), DOCUMENTS.text("abstract-introspection-selections-query"), 6));
    }

    private static Stream<Arguments> introspectionEnablement() {
        return Stream.of(arguments(true, true), arguments(true, false), arguments(false, true), arguments(false, false));
    }

    private static Stream<Arguments> raisedIntrospectionLimits() {
        String fields = DOCUMENTS.text("toggling-introspection-enablement-keeps-the-configured-thresholds-query") + aliasedFields("name", 500) + " } }";
        String depth = DOCUMENTS.text("introspection-levels-query-template").formatted(nestedTypeSelection(19));
        return Stream.of(
                arguments("501 merged fields accepted with higher cap", fields,
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxIntrospectionMergedFieldCount(501)),
                        QueryComplexityLimits.DEFAULT, "501 merged fields"),
                arguments("depth 21 accepted with higher cap", depth,
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.maxIntrospectionDepth(21)),
                        QueryComplexityLimits.DEFAULT, "Query depth 21"));
    }

    private static Stream<Arguments> introspectionErrorRepresentations() {
        return Stream.of("introspection fields", "introspection depth", "general fields", "general depth", "restricted coordinate", "mixed operation")
                .flatMap(violation -> Stream.of(true, false).map(rulesEnabled -> introspectionError(violation, rulesEnabled)));
    }

    private static Stream<Arguments> generalLimitsWithIntrospectionDisabled() {
        QueryComplexityLimits disabled = QueryComplexityLimits.DEFAULT.transform(builder -> builder.introspectionLimitsEnabled(false));
        return Stream.of(
                arguments(ValidationErrorType.MaxQueryMergedFieldCountExceeded,
                        disabled.transform(builder -> builder.maxMergedFieldCount(1))),
                arguments(ValidationErrorType.MaxQueryDepthExceeded, disabled.transform(builder -> builder.maxDepth(1))),
                arguments(ValidationErrorType.MaxQueryFieldOccurrencesExceeded,
                        disabled.transform(builder -> builder.maxFieldOccurrences(1))));
    }

    private static Stream<Arguments> validationRulePredicates() {
        Predicate<OperationValidationRule> excludeOverlap = rule -> rule != OperationValidationRule.OVERLAPPING_FIELDS_CAN_BE_MERGED;
        Predicate<OperationValidationRule> excludeUnknownArguments = rule -> rule != OperationValidationRule.KNOWN_ARGUMENT_NAMES;
        String repeated = DOCUMENTS.text("validation-rule-predicates-query");
        return Stream.of(
                arguments("reject repeated coordinates with overlap disabled", repeated, excludeOverlap, QueryComplexityLimits.DEFAULT, true),
                arguments("allow mergeable coordinates with overlap disabled",
                        DOCUMENTS.text("accepted-introspection-requests-query-3"), excludeOverlap, QueryComplexityLimits.DEFAULT, false),
                arguments("reject repeated coordinates with every rule disabled", repeated,
                        (Predicate<OperationValidationRule>) rule -> false, QueryComplexityLimits.DEFAULT, true),
                arguments("disabling introspection composes with custom rules", DOCUMENTS.text("validation-rule-predicates-query-2"), excludeUnknownArguments,
                        QueryComplexityLimits.DEFAULT.transform(builder -> builder.introspectionLimitsEnabled(false)), false));
    }

    private static Arguments introspectionError(String violation, boolean rulesEnabled) {
        QueryComplexityLimits limits = QueryComplexityLimits.DEFAULT.transform(builder -> {
            builder.maxMergedFieldCount(violation.equals("general fields") ? 3 : 10_000);
            builder.maxDepth(violation.equals("general depth") ? 2 : 100);
            builder.maxIntrospectionMergedFieldCount(
                    violation.equals("introspection fields") || violation.equals("mixed operation") ? 3 : 500);
            builder.maxIntrospectionDepth(violation.equals("introspection depth") ? 2 : 20);
        });
        String query = switch (violation) {
            case "restricted coordinate" -> DOCUMENTS.text("preserves-restricted-coordinates-with-directive-introspection-query");
            case "mixed operation" -> DOCUMENTS.text("introspection-error-query");
            default -> DOCUMENTS.text("introspection-error-query-2");
        };
        String detail = switch (violation) {
            case "restricted coordinate" -> "__Type.fields is present too often!";
            case "introspection depth", "general depth" ->
                    "the query is too big: Query depth 3 exceeds maximum allowed depth 2";
            default -> "the query is too big: Query has 4 merged fields, exceeding the maximum allowed 3";
        };
        return arguments(violation, rulesEnabled, query, limits, detail);
    }

    private static Stream<Arguments> instrumentedValidationErrors() {
        return Stream.of(
                arguments("default complexity", ANALYSIS_SCHEMA, COMPLEXITY_QUERY, new MaxQueryComplexityInstrumentation(10),
                        "maximum query complexity exceeded 11 > 10"),
                arguments("typename contributes no complexity", DOCUMENTS.text("instrumented-validation-errors-schema"), DOCUMENTS.text("instrumented-validation-errors-query"),
                        new MaxQueryComplexityInstrumentation(1), "maximum query complexity exceeded 2 > 1"),
                arguments("complexity with a default variable", DOCUMENTS.text("instrumented-validation-errors-schema-2"),
                        DOCUMENTS.text("instrumented-validation-errors-query-2"),
                        new MaxQueryComplexityInstrumentation(0), "maximum query complexity exceeded 1 > 0"),
                arguments("sibling complexity sum saturates", DOCUMENTS.text("instrumented-validation-errors-schema-3"),
                        DOCUMENTS.text("instrumented-validation-errors-query-3"),
                        new MaxQueryComplexityInstrumentation(1000, (environment, childCost) -> {
                            Integer first = environment.getArguments().get("first") instanceof Integer count ? count : null;
                            long cost = (first == null ? 1L : first) * (1L + childCost);
                            return (int) Math.min(cost, Integer.MAX_VALUE);
                        }), "maximum query complexity exceeded 2147483647 > 1000"),
                arguments("custom calculator result", ANALYSIS_SCHEMA, COMPLEXITY_QUERY,
                        new MaxQueryComplexityInstrumentation(19, (environment, childCost) ->
                                environment.getField().getName().equals("foo") ? 10 : 1),
                        "maximum query complexity exceeded 20 > 19"),
                arguments("query depth one beyond the limit", ANALYSIS_SCHEMA, DEPTH_QUERY, new MaxQueryDepthInstrumentation(6),
                        "maximum query depth exceeded 7 > 6"));
    }

    private static Stream<Arguments> instrumentedGraphQLValidationErrors() {
        Stream<Arguments> depths = Stream.of(
                Map.entry("depth-four-nested-fields", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query")),
                Map.entry("depth-three-nested-fields", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-2")),
                Map.entry("depth-four-nested-fields-repeat", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query")),
                Map.entry("depth-five-nested-fields", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-3")),
                Map.entry("depth-aliased-siblings", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-4")))
                .map(row -> arguments(row.getKey(), row.getValue(), new MaxQueryDepthInstrumentation(3),
                        "maximum query depth exceeded"));
        Stream<Arguments> costs = Stream.of(
                Map.entry("complexity-four-nested-fields", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query")),
                Map.entry("complexity-three-nested-fields", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-2")),
                Map.entry("complexity-four-nested-fields-repeat", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query")),
                Map.entry("complexity-aliased-siblings", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-5")))
                .map(row -> arguments(row.getKey(), row.getValue(), new MaxQueryComplexityInstrumentation(3),
                        "maximum query complexity exceeded"));
        Stream<Arguments> shape = Stream.of(
                arguments("missing subselection with depth instrumentation", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-6"), new MaxQueryDepthInstrumentation(10),
                        "Subselection required"),
                arguments("missing subselection with complexity instrumentation", DOCUMENTS.text("instrumented-graph-ql-validation-errors-query-6"), new MaxQueryComplexityInstrumentation(10),
                        "Subselection required"));
        return Stream.concat(Stream.concat(depths, costs), shape);
    }

    private static Stream<Arguments> fieldValidationSelections() {
        return Stream.of(
                arguments("different arguments in repeated fragments",
                        DOCUMENTS.text("field-validation-selections-selection"),
                        DOCUMENTS.text("field-validation-selections-query"), true, List.of("notOK", "alsoNotOK")),
                arguments("aliases retain distinct arguments",
                        DOCUMENTS.text("field-validation-selections-selection-2"),
                        "", false, List.of("alias1", "alias2")));
    }

    private static Stream<Arguments> invalidDirectivePlacements() {
        return Stream.of(
                arguments("a variable-only directive on a field",
                        DOCUMENTS.text("invalid-directive-placements-query"),
                        "Validation error (MisplacedDirective@[f]) : Directive 'variableDirective' not allowed here"),
                arguments("an argument-definition directive on a variable",
                        DOCUMENTS.text("invalid-directive-placements-query-2"),
                        "Validation error (MisplacedDirective) : Directive 'argumentDirective' not allowed here"));
    }

    // Fixtures and assertions

    private static GraphQL instrumentedGraphQL(String sdl, Instrumentation instrumentation) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();
        return ContractSchema.graphQLBuilder(sdl, wiring).instrumentation(instrumentation).build();
    }

    private static ExecutionInput instrumentedRequest(String query, AtomicInteger fetches) {
        return ExecutionInput.newExecutionInput(query)
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, fetches))
                .build();
    }

    private static Map<String, Object> fieldValidationVariables(String format) {
        return Map.of("stringVar", "stringValue", "intVar", 666, "inputDataVar", Map.of("string", "string", "int", 0),
                "idVar", "ID12345", "fmt1Var", format);
    }

    private static FieldAndArguments fieldAt(FieldValidationEnvironment environment, String path) {
        return environment.getFieldsByPath().get(ResultPath.parse(path)).get(0);
    }

    private static void assertFieldValidationArguments(FieldValidationEnvironment environment) {
        assertThat(environment.getFields()).hasSize(5);
        assertThat(fieldAt(environment, "/field1").getArgumentValuesByName()).containsExactlyInAnyOrderEntriesOf(
                Map.of("inputData", Map.of("string", "string", "int", 0), "id", "ID12345"));
        assertThat(fieldAt(environment, "/field2").getArgumentValuesByName()).containsEntry("stringArg", "stringValue");
        assertThat(fieldAt(environment, "/field3").getArgumentValuesByName()).containsEntry("intArg", 666);
        assertThat(environment.getFieldsByPath()).doesNotContainKey(ResultPath.parse("/noArgField"));
        FieldAndArguments inline = fieldAt(environment, "/field1/informationLink/informationString");
        assertThat(inline.getArgumentValuesByName()).containsEntry("fmt1", "inlineFmt1").containsEntry("fmt2", "defaultFmt2");
        FieldAndArguments nested = fieldAt(environment, "/field1/informationLink/informationLink/informationString");
        assertThat(nested.getArgumentValuesByName()).containsEntry("fmt1", "fmt1Value").containsEntry("fmt2", "defaultFmt2");
        FieldAndArguments parent = nested.getParentFieldAndArguments();
        assertThat(parent.getPath().toString()).isEqualTo("/field1/informationLink/informationLink");
        assertThat(parent.getParentFieldAndArguments().getPath().toString()).isEqualTo("/field1/informationLink");
        assertThat(parent.getParentFieldAndArguments().getParentFieldAndArguments().getPath().toString()).isEqualTo("/field1");
    }

    private static ExecutionInput introspectionRequest(String query, @Nullable String operationName, QueryComplexityLimits limits) {
        return ExecutionInput.newExecutionInput(query)
                .operationName(operationName)
                .root(Map.of("normalField", "value", "node", Map.of("name", "node"), "union", Map.of("name", "member")))
                .graphQLContext(context -> context.put(QueryComplexityLimits.KEY, limits))
                .build();
    }

    private static void assertBadFaith(ExecutionResult result, String detail) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(BadFaithIntrospectionError.class,
                error -> assertThat(error.getMessage()).contains(detail));
    }

    private static void assertSingleValidationError(ExecutionResult result, ValidationErrorType type) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class,
                error -> assertThat(error.getValidationErrorType()).isEqualTo(type));
    }

    private static void assertLimitResponse(ExecutionResult result, ValidationErrorType relaxed, ValidationErrorType error) {
        if (relaxed == error) {
            assertSuccessfulResult(result);
            return;
        }
        assertSingleValidationError(result, error);
    }

    private static void assertIntrospectionEnablement(ExecutionResult result, boolean enabled) {
        if (enabled) {
            assertBadFaith(result, "Query.__type");
            return;
        }
        assertSuccessfulData(result, Map.of("a", Map.of("name", "Query"), "b", Map.of("name", "Query")));
    }

    private static Arguments acceptedIntrospection(String scenario, String query) {
        return acceptedIntrospection(scenario, query, QueryComplexityLimits.DEFAULT);
    }

    private static Arguments acceptedIntrospection(String scenario, String query, QueryComplexityLimits limits) {
        return arguments(scenario, query, null, limits);
    }

    private static Arguments rejectedIntrospection(String scenario, String query, String detail) {
        return arguments(scenario, query, null, detail);
    }

    private static String introspectionRoot(String field, String selection, String alias) {
        String template = field.equals("__schema") ? "schema-introspection-root" : "type-introspection-root";
        return DOCUMENTS.text(template).formatted(alias, selection);
    }

    private static String introspectionPlacement(String selection, String placement) {
        return switch (placement) {
            case "inline" -> DOCUMENTS.text("introspection-placement-query").formatted(selection);
            case "named chain" -> DOCUMENTS.text("introspection-placement-query-2").formatted(selection);
            case "shared fragments" -> DOCUMENTS.text("introspection-placement-query-3").formatted(selection);
            default -> throw new IllegalArgumentException(placement);
        };
    }

    private static String aliasedFields(String field, int count) {
        StringBuilder selections = new StringBuilder();
        for (int index = 1; index <= count; index++) {
            selections.append("n").append(index).append(": ").append(field).append(" ");
        }
        return selections.toString();
    }

    private static String nestedTypeSelection(int levels) {
        return nestedSelection("ofType", levels);
    }

    private static String nestedSelection(String field, int levels) {
        return DOCUMENTS.text("nested-selection-prefix").formatted(field).repeat(levels)
                + "name" + DOCUMENTS.text("nested-selection-suffix").repeat(levels);
    }

    private static String recursiveIntrospection(int depth) {
        StringBuilder query = new StringBuilder(DOCUMENTS.text("recursive-introspection-query"));
        for (int index = 1; index < depth; index++) {
            query.append(DOCUMENTS.text("recursive-introspection-fragment").formatted(index, index + 1, index + 1));
        }
        return query.append(DOCUMENTS.text("recursive-introspection-leaf").formatted(depth)).toString();
    }

    private static String cachedTypeFields(int leaves) {
        return DOCUMENTS.text("cached-type-fields-query").formatted(aliasedFields("name", leaves));
    }

    private static String mixedIntrospection(int leaves, boolean normalFirst) {
        String normal = DOCUMENTS.text("mixed-introspection-query");
        String introspection = DOCUMENTS.text("mixed-introspection-query-2");
        String fragment = DOCUMENTS.text("mixed-introspection-query-3").formatted(aliasedFields("name", leaves));
        return (normalFirst ? normal + introspection : introspection + normal) + fragment;
    }

    private static String sharedIntrospection(String extra) {
        return DOCUMENTS.text("shared-introspection-query").formatted(extra);
    }

    private static GraphQL abstractIntrospectionGraphQL() {
        String schema = DOCUMENTS.text("abstract-introspection-graph-ql-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("I", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("A")))
                .type("U", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("A")))
                .build();
        return ContractSchema.graphQL(schema, wiring);
    }

    private static void assertLocalizedValidationMessage(ExecutionResult result, String message) {
        assertSingleValidationError(result, ValidationErrorType.SubselectionRequired);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(message);
    }

    private static void assertValidationErrors(ExecutionResult result, List<ContractFixture> expectedErrors) {
        var errors = result.getErrors();
        assertThat(errors).as("response %s", result.toSpecification()).hasSameSizeAs(expectedErrors);
        for (int index = 0; index < expectedErrors.size(); index++) {
            ContractFixture expected = expectedErrors.get(index);
            assertThat(errors).element(index).isInstanceOfSatisfying(ValidationError.class,
                    error -> assertValidationError(expected, error));
        }
    }

    private static void assertValidationError(ContractFixture expected, ValidationError observed) {
        assertThat(observed.getValidationErrorType().toString()).isEqualTo(expected.text("type"));
        if (!expected.text("message").isEmpty()) {
            assertThat(observed.getMessage()).isEqualTo(expected.text("message"));
        }
        if (expected.has("path")) {
            assertThat(String.join("/", observed.getQueryPath())).isEqualTo(expected.text("path"));
        }
        if (expected.has("locations")) {
            List<String> expectedLocations = expected.strings("locations");
            List<SourceLocation> locations = observed.getLocations();
            assertThat(locations.stream()
                    .map(location -> location.getLine() + ":" + location.getColumn()).toList()).isEqualTo(expectedLocations);
        }
    }

    private static ExecutionInput validationRequest(ContractFixture testCase, GraphQLSchema schema, AtomicInteger fetches) {
        String query = testCase.text("query");
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(query)
                .locale(Locale.forLanguageTag(testCase.text("locale")))
                .variables(validationVariables(testCase, schema));
        if (testCase.has("operation")) {
            input.operationName(testCase.text("operation"));
        }
        input.graphQLContext(context -> {
            context.put(ValidationFixtureWiring.FETCH_COUNT, fetches);
            if (testCase.has("limits")) {
                context.put(QueryComplexityLimits.KEY, validationLimits(testCase.row("limits")));
            }
            if (testCase.has("rules")) {
                List<String> enabled = testCase.strings("rules");
                Predicate<OperationValidationRule> rules = rule -> enabled.contains(rule.name());
                context.put(INTERNAL_VALIDATION_PREDICATE_HINT, rules);
            }
            if (testCase.has("parserTokens")) {
                context.put(ParserOptions.class, ParserOptions.getDefaultOperationParserOptions().transform(options ->
                        options.maxTokens(testCase.integer("parserTokens"))));
            }
        });
        if (testCase.flag("incremental")) {
            GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(true);
        }
        return input.build();
    }

    private static Map<String, Object> validationVariables(ContractFixture testCase, GraphQLSchema schema) {
        Map<String, Object> variables = new LinkedHashMap<>();
        testCase.rows("variables").forEach(variable -> {
            String type = variable.text("type");
            String name = variable.text("name");
            Object value = type.startsWith("[")
                    ? List.of()
                    : ValidationFixtureWiring.sampleInput(schema.getType(type.replace("!", "")), name);
            variables.put(name, "Boolean".equals(type) && "ifVar".equals(name) ? false : value);
        });
        return variables;
    }

    private static QueryComplexityLimits validationLimits(ContractFixture element) {
        return QueryComplexityLimits.DEFAULT.transform(limits -> {
            limits.maxDepth(element.integer("depth"));
            limits.maxMergedFieldCount(element.integer("merged"));
            limits.maxFieldOccurrences(element.integer("occurrences"));
            limits.introspectionLimitsEnabled(element.flag("introspection"));
            limits.maxIntrospectionMergedFieldCount(element.integer("introspectionMerged"));
            limits.maxIntrospectionDepth(element.integer("introspectionDepth"));
        });
    }

    private static GraphQL validationGraphQL(String schemaName) throws IOException {
        GraphQL saved = VALIDATION_ENGINES.get(schemaName);
        if (saved != null) {
            return saved;
        }
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();
        GraphQL graphQL = ContractSchema.graphQL(VALIDATION_SCHEMAS.text(schemaName), wiring);
        VALIDATION_ENGINES.put(schemaName, graphQL);
        return graphQL;
    }

    private static List<String> words(String text) {
        return text.isBlank() ? List.of() : List.of(text.split(" "));
    }

    private static ExecutionInput fragmentRequest(String query, QueryComplexityLimits limits) {
        return ExecutionInput.newExecutionInput(query)
                .root(Map.of("node", Map.of("name", "value")))
                .graphQLContext(context -> context.put(QueryComplexityLimits.KEY, limits))
                .build();
    }

    private static String fragmentChain(int length, String lastSelection) {
        return fragmentChain(length, "Node", lastSelection);
    }

    private static Document deepInlineFragmentDocument(int depth) {
        SelectionSet selections = new SelectionSet(List.of(new Field("name")));
        for (int index = 0; index < depth; index++) {
            selections = new SelectionSet(List.of(InlineFragment.newInlineFragment().selectionSet(selections).build()));
        }
        Field node = Field.newField("node").selectionSet(selections).build();
        OperationDefinition operation = OperationDefinition.newOperationDefinition()
                .selectionSet(new SelectionSet(List.of(node))).build();
        return new Document(List.of(operation));
    }

    private static String fragmentChain(int length, String type, String lastSelection) {
        StringBuilder document = new StringBuilder();
        for (int index = 0; index < length; index++) {
            String selection = index + 1 == length ? lastSelection : "...Part" + (index + 1);
            document.append(DOCUMENTS.text("fragment-chain-definition").formatted(index, type, selection));
        }
        return document.toString();
    }

    private static GraphQL validationGraphQLForRootFragments() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build();
        return ContractSchema.graphQL(DOCUMENTS.text("validation-graph-ql-for-root-fragments-schema"), wiring);
    }

    private static void assertValidationErrorKind(ExecutionResult result, ValidationErrorType type) {
        assertRequestError(result);
        assertThat(result.getErrors()).anySatisfy(error -> assertThat(error)
                .isInstanceOfSatisfying(ValidationError.class,
                        validationError -> assertThat(validationError.getValidationErrorType()).isEqualTo(type)));
    }

    private static List<Field> requestedFields(Document document) {
        ArrayDeque<Node<?>> pending = new ArrayDeque<>();
        document.getChildren().forEach(pending::add);
        List<Field> fields = new ArrayList<>();
        while (!pending.isEmpty()) {
            Node<?> node = pending.remove();
            if (node instanceof Field field) {
                fields.add(field);
            }
            node.getChildren().forEach(pending::add);
        }
        return fields;
    }

    private static int normalizedFieldCount(List<ExecutableNormalizedField> fields) {
        return fields.stream().mapToInt(field -> 1 + normalizedFieldCount(field.getChildren())).sum();
    }

    private static GraphQL largeOperationGraphQL() throws IOException {
        if (largeGraphQL != null) {
            return largeGraphQL;
        }
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        for (int part = 1; part <= 4; part++) {
            registry.merge(new SchemaParser().parse(LARGE_DOCUMENTS.text("schema-6-part-" + part)));
        }
        largeGraphQL = ContractSchema.graphQLBuilder(registry, RuntimeWiring.MOCKED_WIRING)
                .instrumentation(new LargeOperationVariables())
                .build();
        return largeGraphQL;
    }

    private static ExecutionInput largeOperationRequest(String query, ParserOptions options, QueryComplexityLimits limits) {
        return ExecutionInput.newExecutionInput(query)
                .root(Map.of("me", Map.of()))
                .graphQLContext(Map.of(ParserOptions.class, options, QueryComplexityLimits.KEY, limits))
                .build();
    }


    private static void assertLargeOperationSucceeded(ExecutionResult result) {
        assertSuccessfulResult(result);
        assertThat(result.<Object>getData()).isNotNull();
    }

    private static Arguments validationBoundary(String name, ObjIntConsumer<QueryComplexityLimits.Builder> setter,
                                                int limit, ValidationErrorType expected) {
        return arguments(name, setter, limit, expected);
    }

    private static Arguments parserBoundary(String name, ObjIntConsumer<ParserOptions.Builder> setter, int limit) {
        return arguments(name, setter, limit);
    }
}

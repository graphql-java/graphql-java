package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ParseCountingInstrumentation;
import graphql.contract.helper.PreparsedRequestInstrumentation;
import graphql.contract.helper.RequestStateCapture;
import graphql.execution.UnknownOperationException;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.preparsed.NoOpPreparsedDocumentProvider;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import graphql.execution.preparsed.persisted.ApolloPersistedQuerySupport;
import graphql.execution.preparsed.persisted.InMemoryPersistedQueryCache;
import graphql.language.SourceLocation;
import graphql.parser.ParserOptions;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.execution.preparsed.persisted.PersistedQuerySupport.PERSISTED_QUERY_MARKER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class RequestContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/request-documents.yaml");

    private static final String PARSER_SCHEMA = DOCUMENTS.text("parser-schema");
    private static final GraphQL PARSER_GRAPHQL = ContractSchema.graphQL(PARSER_SCHEMA,
            RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                    .dataFetcher("echo", environment -> environment.getArgument("input"))
                    .dataFetcher("number", environment -> environment.getArgument("input"))).build());

    private static final String QUERY_ONE = DOCUMENTS.text("query-one");
    private static final String HASH_ONE = "761cd68b4afb3a824091884dd6cb759b5d068102c293af5a0bc2023bbf8fdb9f";
    private static final String QUERY_TWO = DOCUMENTS.text("query-two");
    private static final String HASH_TWO = "6e0a57aac0c8280588155e6d93436ad313e4c441b4e356703bdc297e32123d8f";

    // String parsing and request limits

    @ParameterizedTest(name = "[{index}] literal={0}")
    @MethodSource("acceptedStrings")
    public void parsesStringLiteralBeforePassingItToAResolver(String literal, String expected) {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("parses-string-literal-before-passing-it-to-a-resolver-query") + literal + DOCUMENTS.text("parses-string-literal-before-passing-it-to-a-resolver-query-2")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", expected));
    }

    @ParameterizedTest(name = "[{index}] literal={0}")
    @ValueSource(strings = {
            "\\ud83c", "\\ud83c\\u0041", "\\udf7a", "\\u{df7a}",
            "\\u{d83c}\\u{0041}", "\\u{110000}", "\\u{FFFFFFFFFF}",
            "\\ud83c\\u{", "\\ud83cA", "\\ud83c\\n"
    })
    public void malformedUnicodeLiteralReturnsAnInvalidSyntaxError(String malformed) {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("malformed-unicode-literal-returns-an-invalid-syntax-error-query") + malformed + DOCUMENTS.text("malformed-unicode-literal-returns-an-invalid-syntax-error-query-2")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(InvalidSyntaxError.class, error ->
                        assertThat(error.getLocations()).isNotEmpty());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("lineTerminators")
    public void validationErrorKeepsSourceLocationAcrossLineTerminators(String lineTerminator) {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("validation-error-keeps-source-location-across-line-terminators-query") + lineTerminator + DOCUMENTS.text("validation-error-keeps-source-location-across-line-terminators-query-2")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ValidationError.class, error ->
                        assertThat(error.getLocations()).isEqualTo(List.of(new SourceLocation(2, 2))));
    }

    @Test
    public void validationLocationUsesTheBeginningOfTheCrTerminatedLine() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("validation-location-uses-the-beginning-of-the-cr-terminated-line-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("validation-location-uses-the-beginning-of-the-cr-terminated-line-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.FieldUndefined);
            assertThat(error.getLocations()).containsExactly(new SourceLocation(2, 3));
        });
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("lineTerminators")
    public void blockStringNormalizesLineTerminators(String lineTerminator) {
        String value = "\"\"\"" + lineTerminator + "    one" + lineTerminator + "    two" + lineTerminator + "\"\"\"";
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("parses-string-literal-before-passing-it-to-a-resolver-query") + value + DOCUMENTS.text("parses-string-literal-before-passing-it-to-a-resolver-query-2")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "one\ntwo"));
    }

    @ParameterizedTest(name = "[{index}] literal={0}")
    @ValueSource(strings = {"123456", "-12345", "1.2345", "1e+123", "1.0e12"})
    public void requestNumericLiteralLimitProducesASyntaxError(String numericLiteral) {
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(
                builder -> builder.maxNumericLiteralCharacters(5));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-numeric-literal-limit-produces-a-syntax-error-query") + numericLiteral + DOCUMENTS.text("request-numeric-literal-limit-produces-a-syntax-error-query-2"))
                .locale(Locale.ENGLISH).graphQLContext(context -> context.put(ParserOptions.class, options)).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
                    assertThat(error.getMessage()).contains("more than 5 characters");
                    assertThat(error.getLocations()).isEqualTo(List.of(new SourceLocation(2, 17)));
                });
    }

    @Test
    public void acceptsAnExactlyAtLimitNumberAndIgnoresDigitsInCommentsAndStrings() {
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(
                builder -> builder.maxNumericLiteralCharacters(5));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepts-an-exactly-at-limit-number-and-ignores-digits-in-comments-and-strings-query")).graphQLContext(context -> context.put(ParserOptions.class, options)).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("number", 12345.0, "echo", "123456789"));
    }

    // Operation names

    @Test
    public void selectsOneNamedOperationFromTheDocument() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("selects-one-named-operation-from-the-document-schema"),
                RuntimeWiring.newRuntimeWiring().build());
        String document = DOCUMENTS.text("selects-one-named-operation-from-the-document-query");
        ExecutionInput input = ExecutionInput.newExecutionInput(document)
                .operationName("Second")
                .root(Map.of("chosen", "value"))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("two", "value"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("unknownOperationNames")
    public void requiresAnUnambiguousKnownOperationName(String operationName) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("requires-an-unambiguous-known-operation-name-schema"),
                RuntimeWiring.newRuntimeWiring()
                        .type("Query", query -> query.dataFetcher("value", environment -> fetches.incrementAndGet())).build());
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("requires-an-unambiguous-known-operation-name-query"));
        if (!operationName.isEmpty()) {
            builder.operationName(operationName);
        }
        ExecutionInput input = builder.build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        String message = operationName.isEmpty() ? "Must provide operation name if query contains multiple operations"
                : "Unknown operation named '" + operationName + "'";
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(UnknownOperationException.class,
                error -> assertThat(error.getMessage()).contains(message));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localizedSyntaxErrors")
    public void syntaxErrorFormatsNumbersUsingTheRequestLocale(String label, Locale requestLocale, String suffix) {
        String valid = DOCUMENTS.text("syntax-error-formats-numbers-using-the-request-locale-query");
        String operation = valid + " ".repeat(1233 - valid.length()) + "}";
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions()
                .transform(builder -> builder.redactTokenParserErrorMessages(true));
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).locale(requestLocale)
                .graphQLContext(context -> context.put(ParserOptions.class, options)).build();
        Locale saved = Locale.getDefault();
        Locale savedFormat = Locale.getDefault(Locale.Category.FORMAT);
        Locale savedDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        Locale.setDefault(Locale.forLanguageTag("sl-SI"));
        try {
            ExecutionResult result = PARSER_GRAPHQL.execute(input);

            assertRequestError(result);
            assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
                assertThat(error.getMessage()).endsWith(suffix);
                assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 1234));
            });
        } finally {
            Locale.setDefault(saved);
            Locale.setDefault(Locale.Category.FORMAT, savedFormat);
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay);
        }
    }

    // Persisted queries and preparsed documents

    @Test
    public void firstKnownQueryIsParsedAndLaterRequestsReuseItsDocument() {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(new ApolloPersistedQuerySupport(knownQueries()), instrumentation);
        ExecutionInput knownQuery = persistedRequest(HASH_ONE, null);
        ExecutionInput repeatedLookup = persistedRequest(HASH_ONE, null);
        ExecutionInput knownQueryWithFallback = persistedRequest(HASH_ONE, DOCUMENTS.text("first-known-query-is-parsed-and-later-requests-reuse-its-document-query"));
        ExecutionInput otherKnownQuery = persistedRequest(HASH_TWO, null);

        ExecutionResult first = graphQL.execute(knownQuery);
        ExecutionResult second = graphQL.execute(repeatedLookup);
        ExecutionResult third = graphQL.execute(knownQueryWithFallback);
        ExecutionResult fourth = graphQL.execute(otherKnownQuery);

        assertPersistedResponse(first, "oneTwoThree", "123");
        assertPersistedResponse(second, "oneTwoThree", "123");
        assertPersistedResponse(third, "oneTwoThree", "123");
        assertPersistedResponse(fourth, "fourFiveSix", "456");
        assertThat(instrumentation.getParseCount()).isEqualTo(2);
    }

    @Test
    public void supplyingTheQueryOnACacheMissRegistersIt() {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(new ApolloPersistedQuerySupport(new InMemoryPersistedQueryCache(Map.of())),
                instrumentation);
        ExecutionInput registration = persistedRequest(HASH_ONE, QUERY_ONE);
        ExecutionInput lookup = persistedRequest(HASH_ONE, null);

        ExecutionResult registered = graphQL.execute(registration);
        ExecutionResult cached = graphQL.execute(lookup);

        assertPersistedResponse(registered, "oneTwoThree", "123");
        assertPersistedResponse(cached, "oneTwoThree", "123");
        assertThat(instrumentation.getParseCount()).isEqualTo(1);
    }

    @ParameterizedTest(name = "[{index}] id={0}, error={1}")
    @MethodSource("invalidIds")
    public void missingOrInvalidQueryIdReturnsRequestError(String id, String message) {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(new ApolloPersistedQuerySupport(knownQueries()), instrumentation);
        ExecutionInput input = persistedRequest(id, null);

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo(message);
            assertThat(error.getErrorType().toString()).isEqualTo(message);
            assertThat(error.getExtensions()).containsEntry("persistedQueryId", id);
        });
        assertThat(instrumentation.getParseCount()).isEqualTo(0);
    }

    @Test
    public void requestWithoutHashUsesTheNormalParsingPath() {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(new ApolloPersistedQuerySupport(knownQueries()), instrumentation);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("first-known-query-is-parsed-and-later-requests-reuse-its-document-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertPersistedResponse(result, "normal", "normal");
        assertThat(instrumentation.getParseCount()).isEqualTo(1);
    }

    @Test
    public void noOpPreparsedProviderParsesEveryRequest() {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(NoOpPreparsedDocumentProvider.INSTANCE, instrumentation);
        ExecutionInput firstRequest = ExecutionInput.newExecutionInput(DOCUMENTS.text("first-known-query-is-parsed-and-later-requests-reuse-its-document-query")).build();
        ExecutionInput secondRequest = ExecutionInput.newExecutionInput(DOCUMENTS.text("first-known-query-is-parsed-and-later-requests-reuse-its-document-query")).build();

        ExecutionResult first = graphQL.execute(firstRequest);
        ExecutionResult second = graphQL.execute(secondRequest);

        assertPersistedResponse(first, "normal", "normal");
        assertPersistedResponse(second, "normal", "normal");
        assertThat(instrumentation.getParseCount()).isEqualTo(2);
    }

    @Test
    public void cachedDocumentSkipsParsingAndValidationButStillExecutes() {
        Map<String, CompletableFuture<PreparsedDocumentEntry>> cache = new ConcurrentHashMap<>();
        PreparsedDocumentProvider provider = (input, compute) ->
                cache.computeIfAbsent(input.getQuery(), query -> CompletableFuture.completedFuture(compute.apply(input)));
        PreparsedRequestInstrumentation instrumentation = new PreparsedRequestInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(provider, instrumentation);
        ExecutionInput initial = ExecutionInput.newExecutionInput(QUERY_ONE).build();
        ExecutionInput cached = ExecutionInput.newExecutionInput(QUERY_ONE).build();

        ExecutionResult first = graphQL.execute(initial);
        ExecutionResult second = graphQL.execute(cached);

        assertPersistedResponse(first, "oneTwoThree", "123");
        assertPersistedResponse(second, "oneTwoThree", "123");
        assertThat(instrumentation.getEvents()).containsExactly(
                "execute", "parse", "validate", "execute operation", "execute", "execute operation");
    }

    @Test
    public void preparsedProviderCanReplaceTheQuerySeenByExecution() {
        Map<String, String> queries = Map.of("#A", QUERY_ONE, "#B", QUERY_TWO);
        PreparsedDocumentProvider provider = (input, parseAndValidate) -> {
            ExecutionInput substituted = input.transform(builder -> builder.query(queries.get(input.getQuery())));
            return CompletableFuture.completedFuture(parseAndValidate.apply(substituted));
        };
        PreparsedRequestInstrumentation instrumentation = new PreparsedRequestInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(provider, instrumentation);
        ExecutionInput first = ExecutionInput.newExecutionInput(DOCUMENTS.text("preparsed-provider-can-replace-the-query-seen-by-execution-query")).build();
        ExecutionInput second = ExecutionInput.newExecutionInput(DOCUMENTS.text("preparsed-provider-can-replace-the-query-seen-by-execution-query-2")).build();

        ExecutionResult resultA = graphQL.execute(first);
        ExecutionResult resultB = graphQL.execute(second);

        assertPersistedResponse(resultA, "oneTwoThree", "123");
        assertPersistedResponse(resultB, "fourFiveSix", "456");
        assertThat(instrumentation.getOperationQueries()).containsExactly(QUERY_ONE, QUERY_TWO);
    }

    // Validation of preparsed documents

    @Test
    public void returnsTheSameValidationErrorsFromFreshAndCachedRequests() {
        Map<String, CompletableFuture<PreparsedDocumentEntry>> cache = new ConcurrentHashMap<>();
        PreparsedDocumentProvider provider = (input, compute) ->
                cache.computeIfAbsent(input.getQuery(), query -> CompletableFuture.completedFuture(compute.apply(input)));
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(provider, instrumentation);
        String query = DOCUMENTS.text("returns-the-same-validation-errors-from-fresh-and-cached-requests-query");
        ExecutionInput fresh = ExecutionInput.newExecutionInput(query).build();
        ExecutionInput cached = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult first = graphQL.execute(fresh);
        ExecutionResult second = graphQL.execute(cached);

        assertRequestError(first);
        assertRequestError(second);
        assertThat(first.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class,
                error -> assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.FieldUndefined));
        assertThat(second.getErrors()).isEqualTo(first.getErrors());
        assertThat(instrumentation.getParseCount()).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidOperationSyntax")
    public void invalidOperationSyntaxReportsWhereParsingFailed(
            String scenario, String query, int column, String expectedMessage) {
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.InvalidSyntax);
            assertThat(error.getMessage()).contains(expectedMessage);
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, column));
        });
    }

    @Test
    public void statementWithAnExtraClosingBraceReturnsASyntaxError() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("statement-with-an-extra-closing-brace-returns-a-syntax-error-query")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOf(InvalidSyntaxError.class);
    }

    @Test
    public void blockStringRetainsItsUnindentedLineBreaks() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("block-string-retains-its-unindented-line-breaks-query")).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "world\nover\nmany lines"));
    }

    @Test
    public void executesAnInputBuilderDirectly() {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(DOCUMENTS.text("executes-an-input-builder-directly-query"));

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "world"));
    }

    @Test
    public void executesAnInputBuilderFunctionDirectly() {
        UnaryOperator<ExecutionInput.Builder> configure = input -> input.query(DOCUMENTS.text("executes-an-input-builder-directly-query"));

        ExecutionResult result = PARSER_GRAPHQL.execute(configure);

        assertSuccessfulData(result, Map.of("echo", "world"));
    }

    @Test
    public void executesAnInputBuilderAsynchronously() {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(DOCUMENTS.text("executes-an-input-builder-directly-query"));

        ExecutionResult result = PARSER_GRAPHQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("echo", "world"));
    }

    @Test
    public void executesAnInputBuilderFunctionAsynchronously() {
        UnaryOperator<ExecutionInput.Builder> configure = input -> input.query(DOCUMENTS.text("executes-an-input-builder-directly-query"));

        ExecutionResult result = PARSER_GRAPHQL.executeAsync(configure).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("echo", "world"));
    }

    @Test
    public void executionIdExistsWhenInstrumentationStateIsCreated() {
        RequestStateCapture stateCapture = new RequestStateCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("requires-an-unambiguous-known-operation-name-schema"), RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(stateCapture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-id-exists-when-instrumentation-state-is-created-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__typename", "Query"));
        assertThat(stateCapture.getInput().getExecutionId()).isNotNull();
    }

    @Test
    public void localeFallsBackBeforeReportingAValidationError() {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("locale-falls-back-before-reporting-a-validation-error-query")).locale(null).build();

        ExecutionResult result = PARSER_GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOf(ValidationError.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("persistedMarkerInputs")
    public void resolvesPersistedQueryWhenOperationTextIsMissing(
            String scenario, ExecutionInput input) {
        ParseCountingInstrumentation instrumentation = new ParseCountingInstrumentation();
        GraphQL graphQL = persistedQueryGraphQL(new ApolloPersistedQuerySupport(knownQueries()), instrumentation);

        ExecutionResult result = graphQL.execute(input);

        assertThat(input.getQuery()).isEqualTo(PERSISTED_QUERY_MARKER);
        assertPersistedResponse(result, "oneTwoThree", "123");
        assertThat(instrumentation.getParseCount()).isEqualTo(1);
    }

    // Parameter sources

    private static Stream<Arguments> invalidOperationSyntax() {
        return Stream.of(
                arguments("unexpected opening parenthesis", DOCUMENTS.text("invalid-operation-syntax-query"), 9, "Invalid syntax"),
                arguments("unexpected list bracket", DOCUMENTS.text("invalid-operation-syntax-query-2"), 8, "Invalid syntax"),
                arguments("unpaired leading surrogate", DOCUMENTS.text("invalid-operation-syntax-query-3"), 13,
                        "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate."));
    }

    private static Stream<Arguments> persistedMarkerInputs() {
        return Stream.of(
                arguments("null query", ExecutionInput.newExecutionInput().query(null)
                        .extensions(Map.of("persistedQuery", Map.of("version", 1, "sha256Hash", HASH_ONE))).build()),
                arguments("empty query", ExecutionInput.newExecutionInput().query(DOCUMENTS.text("empty-query"))
                        .extensions(Map.of("persistedQuery", Map.of("version", 1, "sha256Hash", HASH_ONE))).build()));
    }



    private static Stream<Arguments> lineTerminators() {
        return Stream.of(
                arguments(named("LF", "\n")),
                arguments(named("CR", "\r")),
                arguments(named("CRLF", "\r\n")));
    }

    private static Stream<Arguments> unknownOperationNames() {
        return Stream.of(
                arguments(named("no operation name", "")),
                arguments(named("unknown operation name", "Missing")));
    }

    private static Stream<Arguments> acceptedStrings() {
        return Stream.of(
                arguments("\"simple quoted\"", "simple quoted"),
                arguments("\"{\\\"name\\\": \\\"graphql\\\", \\\"year\\\": 2015}\"",
                        DOCUMENTS.text("accepted-strings-query")),
                arguments("\"\\\"\"", "\""),
                arguments("\"\\ud83c\\udf7a\"", "🍺"),
                arguments("\"\\u{1F37A}\"", "🍺"),
                arguments("\"\\u{d83c}\\udf7a\"", "🍺"),
                arguments("\"\\ud83c\\u{df7a}\"", "🍺"),
                arguments("\"\\u{d83c}\\u{df7a}\"", "🍺"),
                arguments("\"🍺\"", "🍺"),
                arguments("\"\\u5564\\u9152\"", "啤酒"),
                arguments("\"\\n\\r\\t\"", "\n\r\t"),
                arguments("\"\"\"triple quoted\"\"\"", "triple quoted"),
                arguments("\"\"\"embedded \\\"\"\" and \\n\"\"\"", "embedded \"\"\" and \\n"),
                arguments("\"\"\"\n    Hello,\n      World!\n\n    Yours,\n      GraphQL.\n\"\"\"",
                        "Hello,\n  World!\n\nYours,\n  GraphQL."),
                arguments("\"\"\"\n\n    first\n      indented\n\n\"\"\"", "first\n  indented"),
                arguments("\"\"\"  first\n    second\n\"\"\"", "  first\nsecond"),
                arguments("\"\"\"first  \n    second  \n\"\"\"", "first  \nsecond  "));
    }

    private static Stream<Arguments> localizedSyntaxErrors() {
        return Stream.of(
                arguments("English request", Locale.ENGLISH, "Offending token at line 1 column 1,234"),
                arguments("German request", Locale.GERMAN, "Ungültiges Token in Zeile 1 Spalte 1.234"));
    }

    private static Stream<Arguments> invalidIds() {
        return Stream.of(
                arguments("unknown", "PersistedQueryNotFound"),
                arguments("wrong-hash", "PersistedQueryIdInvalid"));
    }

    // Fixtures and assertions

    private static InMemoryPersistedQueryCache knownQueries() {
        return new InMemoryPersistedQueryCache(Map.of(HASH_ONE, QUERY_ONE, HASH_TWO, QUERY_TWO,
                "wrong-hash", QUERY_TWO));
    }

    private static ExecutionInput persistedRequest(String id, String query) {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput()
                .extensions(Map.of("persistedQuery", Map.of("version", 1, "sha256Hash", id)));
        if (query != null) {
            input.query(query);
        }
        return input.build();
    }

    private static GraphQL persistedQueryGraphQL(PreparsedDocumentProvider provider, Instrumentation instrumentation) {
        String sdl = DOCUMENTS.text("persisted-query-graph-ql-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("oneTwoThree", env -> "123")
                        .dataFetcher("fourFiveSix", env -> "456")
                        .dataFetcher("normal", env -> "normal"))
                .build();
        return ContractSchema.graphQLBuilder(sdl, wiring)
                .preparsedDocumentProvider(provider)
                .instrumentation(instrumentation)
                .build();
    }

    private static void assertPersistedResponse(ExecutionResult result, String field, String value) {
        assertSuccessfulData(result, Map.of(field, value));
    }
}

package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.NumberTokenCoercing;
import graphql.contract.helper.ValidationCapture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.language.ArrayValue;
import graphql.language.BooleanValue;
import graphql.language.Comment;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FloatValue;
import graphql.language.FragmentDefinition;
import graphql.language.IgnoredChar;
import graphql.language.IgnoredChars;
import graphql.language.InlineFragment;
import graphql.language.IntValue;
import graphql.language.Node;
import graphql.language.NullValue;
import graphql.language.ObjectValue;
import graphql.language.OperationDefinition;
import graphql.language.SourceLocation;
import graphql.language.StringValue;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.language.AstPrinter.printAstCompact;
import static graphql.language.IgnoredChar.IgnoredCharKind.COMMA;
import static graphql.language.IgnoredChar.IgnoredCharKind.CR;
import static graphql.language.IgnoredChar.IgnoredCharKind.LF;
import static graphql.language.IgnoredChar.IgnoredCharKind.SPACE;
import static graphql.language.IgnoredChar.IgnoredCharKind.TAB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationParsingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/operation-parsing-documents.yaml");

    private static final String SIMPLE_SCHEMA = DOCUMENTS.text("simple-schema");
    private static final RuntimeWiring SIMPLE_WIRING = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder
            .dataFetcher("text", environment -> environment.getArgument("arg"))
            .dataFetcher("number", environment -> environment.getArgument("arg"))
            .dataFetcher("foo", environment -> "foo")
            .dataFetcher("f", environment -> "f")
            .dataFetcher("first", environment -> "first")
            .dataFetcher("second", environment -> "second")
            .dataFetcher("me", environment -> "me")).build();
    private static final String BAD_FRAGMENT = DOCUMENTS.text("bad-fragment");
    private static final String LEFT_IGNORED = " \t\r\n,";
    private static final String RIGHT_IGNORED = ",\r\t\n ";

    @ParameterizedTest(name = "{0}")
    @MethodSource("lineErrors")
    public void requestSyntaxErrorsKeepTheirLineAndColumn(String scenario, String query, int line, int column) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(query, builder -> { });

        ExecutionResult result = graphQL.execute(input);

        assertSyntaxError(result, "Invalid syntax", new SourceLocation(line, column));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("terminators")
    public void requestDocumentPreservesLocationsCommentsAndIgnoredCharacters(String label, String terminator) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        String query = String.join(terminator, DOCUMENTS.text("request-document-preserves-locations-comments-and-ignored-characters-query"), "  first # comment 😀", "  second", DOCUMENTS.text("request-document-preserves-locations-comments-and-ignored-characters-query-2"));
        ExecutionInput input = executionInput(query, builder -> builder.captureLineComments(true).captureIgnoredChars(true));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("first", "first", "second", "second"));
        List<Field> fields = operation(capture).getSelectionSet().getSelectionsOfType(Field.class);
        assertThat(fields).extracting(Field::getSourceLocation)
                .containsExactly(new SourceLocation(2, 3), new SourceLocation(3, 3));
        assertThat(fields.get(1).getComments()).extracting(Comment::getContent).containsExactly(" comment 😀");
        assertThat(ignored(fields.get(0).getIgnoredChars().getLeft())).isEqualTo(terminator + "  ");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("terminators")
    public void requestBlockStringNormalizesTerminatorsBeforeRemovingIndentation(String label, String terminator) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        String literal = String.join(terminator, "\"\"\"", "  first", "    second", "", "  third", "\"\"\"");
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query") + literal + DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("text", "first\n  second\n\nthird"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unicodeSeparators")
    public void unicodeSeparatorsArePreservedInRequestStringsAndComments(String label, String separator) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        String text = "before" + separator + "after";
        String query = DOCUMENTS.text("unicode-separators-query-template").formatted(text);
        ExecutionInput input = executionInput(query, builder -> builder.captureLineComments(true));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("ordinary", text, "block", text));
        assertThat(operation(capture).getSourceLocation()).isEqualTo(new SourceLocation(2, 1));
        assertThat(operation(capture).getComments()).extracting(Comment::getContent).containsExactly(text);
    }

    @Test
    public void requestSyntaxErrorRetainsTheSourcePreview() {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(BAD_FRAGMENT, builder -> { });

        ExecutionResult result = graphQL.execute(input);

        InvalidSyntaxError error = assertSyntaxError(result, "Invalid syntax", new SourceLocation(13, 5));
        assertThat(error.getSourcePreview()).isEqualTo(DOCUMENTS.text("request-syntax-error-retains-the-source-preview-query"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("syntaxFailures")
    public void malformedOperationReturnsOneSyntaxError(String scenario, String query, String message) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(query, builder -> { });

        ExecutionResult result = graphQL.execute(input);

        assertSyntaxError(result, message, null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("redactionCases")
    public void requestParsingCanRedactTheOffendingToken(String scenario, String query, String originalMessage, String redactedMessage) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput normal = executionInput(query, builder -> { });
        ExecutionInput redacted = executionInput(query, builder -> builder.redactTokenParserErrorMessages(true));

        ExecutionResult normalResult = graphQL.execute(normal);
        ExecutionResult redactedResult = graphQL.execute(redacted);

        assertThat(assertSyntaxError(normalResult, originalMessage, null).getMessage()).isEqualTo(originalMessage);
        assertThat(assertSyntaxError(redactedResult, redactedMessage, null).getMessage()).isEqualTo(redactedMessage);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("numericLimits")
    public void operationEnforcesNumericLimitBeforeFetching(String scenario, int limit, String accepted, String rejected) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder ->
                builder.dataFetcher("f", environment -> {
                    fetches.incrementAndGet();
                    return "called";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("operation-enforces-numeric-limit-before-fetching-schema"),
                wiring.transform(builder -> builder.scalar(GraphQLScalarType.newScalar().name("NumberToken")
                        .coercing(new NumberTokenCoercing()).build())));
        ExecutionInput invalid = executionInput(DOCUMENTS.text("operation-enforces-numeric-limit-before-fetching-query-template").formatted(rejected), builder -> builder.maxNumericLiteralCharacters(limit));
        ExecutionInput valid = executionInput(DOCUMENTS.text("accepted-numeric-limit-query-template").formatted(accepted), builder -> builder.maxNumericLiteralCharacters(limit));
        String count = String.format(Locale.ENGLISH, "%,d", limit);

        ExecutionResult rejectedResult = graphQL.execute(invalid);
        ExecutionResult acceptedResult = graphQL.execute(valid);

        InvalidSyntaxError error = assertSyntaxError(rejectedResult, "more than " + count + " characters", new SourceLocation(2, 10));
        assertThat(error.getOffendingToken()).isNull();
        assertSuccessfulData(acceptedResult, Map.of("f", "called"));
        assertThat(fetches).hasValue(1);
    }

    @Test
    public void numericLimitDoesNotCountDigitsInsideCommentsOrStrings() {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        String digits = "9".repeat(2001);
        ExecutionInput input = executionInput(DOCUMENTS.text("numeric-limit-ignores-comment-and-string-template").formatted(digits),
                builder -> builder.maxNumericLiteralCharacters(2000));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("text", digits));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("defaultParserLimits")
    public void operationParserCancelsRequestsExceedingItsDefaultLimits(String scenario, String query, String message) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertSyntaxError(result, message, null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("raisedParserLimits")
    public void executionUsesTheExplicitParserBudget(String scenario, String query, Consumer<ParserOptions.Builder> change) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(query, change);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "f"));
    }

    @Test
    public void requestParsingListenerSeesTheConsumedTokens() {
        List<String> tokens = new ArrayList<>();
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(DOCUMENTS.text("request-parsing-listener-sees-the-consumed-tokens-query"),
                builder -> builder.parsingListener(token -> tokens.add(token.getText())));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("number", 1.0));
        assertThat(tokens).containsExactly("query", "{", "number", "(", "arg", ":", "1", ")", "}");
    }

    @Test
    public void operationReceivesTheDefaultParserOptionsAndTheirJvmWideOverrides() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        String query = DOCUMENTS.text("operation-receives-the-default-parser-options-and-their-jvm-wide-overrides-query");
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();
        ParserOptions defaults = ParserOptions.getDefaultOperationParserOptions();

        try {
            ExecutionResult ordinary = graphQL.execute(input);
            OperationDefinition initial = operation(capture);
            ParserOptions.setDefaultOperationParserOptions(defaults.transform(builder ->
                    builder.captureIgnoredChars(true).captureLineComments(true).maxNumericLiteralCharacters(2)));
            ExecutionResult customized = graphQL.execute(input);
            OperationDefinition updated = operation(capture);
            ExecutionResult rejected = graphQL.execute(ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-receives-the-default-parser-options-and-their-jvm-wide-overrides-query-2"))
                    .locale(Locale.ENGLISH).build());

            assertSuccessfulData(ordinary, Map.of("f", "f"));
            assertSuccessfulData(customized, Map.of("f", "f"));
            assertThat(initial.getComments()).isEmpty();
            assertThat(firstField(initial).getIgnoredChars()).isSameAs(IgnoredChars.EMPTY);
            assertThat(initial.getSourceLocation()).isEqualTo(new SourceLocation(2, 1));
            assertThat(updated.getComments()).extracting(Comment::getContent).containsExactly(" comment");
            assertThat(ignored(firstField(updated).getIgnoredChars().getLeft())).isEqualTo("  ");
            assertSyntaxError(rejected, "more than 2 characters", new SourceLocation(1, 15));
            assertThat(defaults.getMaxCharacters()).isEqualTo(1_048_576);
            assertThat(defaults.getMaxTokens()).isEqualTo(15_000);
            assertThat(defaults.getMaxWhitespaceTokens()).isEqualTo(200_000);
            assertThat(defaults.getMaxNumericLiteralCharacters()).isEqualTo(100);
            assertThat(defaults.isReaderTrackData()).isTrue();
            assertThat(defaults.isRedactTokenParserErrorMessages()).isFalse();
        } finally {
            ParserOptions.setDefaultOperationParserOptions(defaults);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ignoredOperationNodes")
    public void operationNodesCaptureSurroundingIgnoredCharactersOnlyWhenEnabled(String nodeType, String template) {
        ValidationCapture capture = new ValidationCapture();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("f", environment -> "f")).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-nodes-capture-surrounding-ignored-characters-only-when-enabled-schema"), wiring).instrumentation(capture).build();
        String query = template.replace("<", LEFT_IGNORED).replace(">", RIGHT_IGNORED);
        ExecutionInput captureInput = executionInput(query, builder -> builder.captureIgnoredChars(true));
        ExecutionInput noCaptureInput = executionInput(query, builder -> builder.captureIgnoredChars(false));

        ExecutionResult captured = graphQL.execute(captureInput);
        Node<?> capturedNode = findNode(capture.getDocument(), nodeType);
        ExecutionResult uncaptured = graphQL.execute(noCaptureInput);
        Node<?> uncapturedNode = findNode(capture.getDocument(), nodeType);

        assertSuccessfulData(captured, Map.of("f", "f"));
        assertSuccessfulData(uncaptured, Map.of("f", "f"));
        assertThat(ignored(capturedNode.getIgnoredChars().getLeft())).isEqualTo(LEFT_IGNORED);
        assertThat(ignored(capturedNode.getIgnoredChars().getRight())).isEqualTo(RIGHT_IGNORED);
        assertThat(uncapturedNode.getIgnoredChars()).isSameAs(IgnoredChars.EMPTY);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "fragment", "query", "mutation", "subscription", "schema", "scalar", "type", "interface",
            "implements", "enum", "union", "input", "extend", "directive"
    })
    public void graphqlKeywordsAreLegalOperationFieldNames(String field) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("graphql-keywords-are-legal-operation-field-names-schema") + field + DOCUMENTS.text("graphql-keywords-are-legal-operation-field-names-schema-2"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("graphql-keywords-are-legal-operation-field-names-query") + field + DOCUMENTS.text("graphql-keywords-are-legal-operation-field-names-query-2")).root(Map.of(field, "visible")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(field, "visible"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"1.0", "-0.3", "-3.4", "-3.4e3", "3.4E3", "3e4", "123e-4", "1.7976931348155E+308"})
    public void decimalLiteralRetainsItsValueInTheRequestDocumentAndFetcher(String literal) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("decimal-literal-retains-its-value-in-the-request-document-and-fetcher-query") + literal + DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query-2")).build();
        BigDecimal expected = new BigDecimal(literal);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("number", expected.doubleValue()));
        assertThat(firstField(operation(capture)).getArguments()).singleElement().satisfies(argument ->
                assertThat(argument.getValue()).isInstanceOfSatisfying(FloatValue.class,
                        value -> assertThat(value.getValue()).isEqualTo(expected)));
    }

    @Test
    public void explicitNullLiteralsRetainTheirLocationsAndReachTheFetcher() {
        ValidationCapture capture = new ValidationCapture();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("foo",
                environment -> environment.containsArgument("bar") && environment.containsArgument("bell")
                        && environment.getArgument("bar") == null && environment.getArgument("bell") == null)).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("explicit-null-literals-retain-their-locations-and-reach-the-fetcher-schema"), wiring)
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("explicit-null-literals-retain-their-locations-and-reach-the-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", true));
        assertThat(firstField(operation(capture)).getArguments()).satisfiesExactly(
                first -> assertThat(first.getValue()).isInstanceOfSatisfying(NullValue.class,
                        value -> assertThat(value.getSourceLocation()).isEqualTo(new SourceLocation(1, 12))),
                second -> assertThat(second.getValue()).isInstanceOfSatisfying(NullValue.class,
                        value -> assertThat(value.getSourceLocation()).isEqualTo(new SourceLocation(1, 25))));
    }

    @Test
    public void requestSourceLocationCaptureCanBeDisabled() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        ExecutionInput defaultInput = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-source-location-capture-can-be-disabled-query")).build();
        ExecutionInput optOut = executionInput(DOCUMENTS.text("request-source-location-capture-can-be-disabled-query"), builder -> builder.captureSourceLocation(false));

        ExecutionResult ordinary = graphQL.execute(defaultInput);
        Document original = capture.getDocument();
        ExecutionResult noLocations = graphQL.execute(optOut);
        Document locationless = capture.getDocument();

        assertSuccessfulData(ordinary, Map.of("f", "f"));
        assertSuccessfulData(noLocations, Map.of("f", "f"));
        assertThat(original.getSourceLocation()).isEqualTo(new SourceLocation(1, 1));
        assertThat(original.getDefinitions().get(0).getSourceLocation()).isEqualTo(new SourceLocation(1, 1));
        assertThat(locationless.getSourceLocation()).isSameAs(SourceLocation.EMPTY);
        assertThat(locationless.getDefinitions().get(0).getSourceLocation()).isSameAs(SourceLocation.EMPTY);
    }

    @Test
    public void executableDescriptionsSurviveRequestParsing() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("executable-descriptions-survive-request-parsing-schema"),
                RuntimeWiring.newRuntimeWiring().build()).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("executable-descriptions-survive-request-parsing-query")).variables(Map.of("id", "1")).root(Map.of("hero", Map.of("name", "Ada"))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("name", "Ada")));
        OperationDefinition operation = operation(capture);
        assertThat(operation.getDescription().getContent()).isEqualTo("Fetches a hero");
        assertThat(operation.getVariableDefinitions().get(0).getDescription().getContent()).isEqualTo("The hero id");
        assertThat(capture.getDocument().getDefinitionsOfType(FragmentDefinition.class).get(0).getDescription().getContent())
                .isEqualTo("Reusable hero fields");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("variableTypeCases")
    public void requestParsesVariableTypeWrappers(String scenario, String type, String expectedType, String defaultValue, Object expected) {
        ValidationCapture capture = new ValidationCapture();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder
                .dataFetcher("hello", environment -> environment.getArgument("arg"))).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(variableSchema(expectedType),
                variableWiring(expectedType, wiring)).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("request-parses-variable-type-wrappers-query") + type + DOCUMENTS.text("request-parses-variable-type-wrappers-query-2") + defaultValue + DOCUMENTS.text("request-parses-variable-type-wrappers-query-3")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", expected));
        assertThat(operation(capture).getVariableDefinitions()).singleElement().satisfies(definition ->
                assertThat(printAstCompact(definition.getType())).isEqualTo(expectedType));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requestStrings")
    public void stringLiteralsReachTheFetcherWithTheExpectedCharacters(String scenario, String value, String expected) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query") + value + DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("text", expected));
    }

    @ParameterizedTest(name = "capture comments={0}")
    @ValueSource(booleans = {true, false})
    public void requestCommentCaptureKeepsTheStringLiteralUnchanged(boolean captureComments) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        String query = DOCUMENTS.text("request-comment-capture-keeps-the-string-literal-unchanged-query");
        ExecutionInput input = executionInput(query, builder -> builder.captureLineComments(captureComments));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("text", "hello, world"));
        List<String> comments = captureComments ? List.of(" this is some comment, which should be captured") : List.of();
        assertThat(firstField(operation(capture)).getComments()).extracting(Comment::getContent).containsExactlyElementsOf(comments);
        assertThat(capture.getDocument().getComments()).isEmpty();
    }

    @Test
    public void requestParserAllowsEmojiInCapturedComments() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        ExecutionInput input = executionInput(DOCUMENTS.text("request-parser-allows-emoji-in-captured-comments-query"), builder -> builder.captureLineComments(true));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", "foo"));
        assertThat(operation(capture).getComments()).extracting(Comment::getContent).containsExactly(" Represents the 😕 emoji.");
    }

    @Test
    public void requestParserReportsDocumentAndFieldSourceLines() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-parser-reports-document-and-field-source-lines-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("first", "first", "second", "second"));
        assertThat(operation(capture).getSourceLocation()).isEqualTo(new SourceLocation(1, 1));
        assertThat(operation(capture).getSelectionSet().getSelectionsOfType(Field.class)).extracting(Field::getSourceLocation)
                .containsExactly(new SourceLocation(2, 4), new SourceLocation(3, 4));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validQueryShapes")
    public void parsedSelectionsProduceExpectedOperationData(String scenario, String query, Map<String, Object> variables,
                                                              Map<String, Object> expected) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("parsed-selections-produce-expected-operation-data-schema"), RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build())
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(variables)
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
        OperationDefinition operation = operation(capture);
        assertThat(operation.getOperation()).isEqualTo(OperationDefinition.Operation.QUERY);
        List<String> rootFields = scenario.equals("boolean field directives") ? List.of("experimentalField", "controlField")
                : expected.keySet().stream().toList();
        assertThat(operation.getSelectionSet().getSelectionsOfType(Field.class)).extracting(Field::getName)
                .containsExactlyElementsOf(rootFields);
    }

    @Test
    public void inlineFragmentsSelectFieldsOfTheRuntimeType() {
        ValidationCapture capture = new ValidationCapture();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Profile", profile -> profile.typeResolver(environment -> {
            Map<String, Object> source = environment.getObject();
            return environment.getSchema().getObjectType((String) source.get("kind"));
        })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("inline-fragments-select-fields-of-the-runtime-type-schema"), wiring).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("inline-fragments-select-fields-of-the-runtime-type-query")).root(Map.of("profiles", List.of(
                        Map.of("kind", "User", "handle", "zuck", "friends", Map.of("count", 4)),
                        Map.of("kind", "Page", "handle", "cocacola", "likers", Map.of("count", 7))))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("profiles", List.of(
                Map.of("handle", "zuck", "friends", Map.of("count", 4)),
                Map.of("handle", "cocacola", "likers", Map.of("count", 7)))));
        Field profiles = firstField(operation(capture));
        assertThat(profiles.getSelectionSet().getSelectionsOfType(InlineFragment.class))
                .extracting(fragment -> fragment.getTypeCondition().getName()).containsExactly("User", "Page");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("operationKinds")
    public void parserRoutesMutationsAndSubscriptionsToTheirOwnRootTypes(
            String label, String query, OperationDefinition.Operation kind, String name, Map<String, Object> expected) {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("parser-routes-mutations-and-subscriptions-to-their-own-root-types-schema"), RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring()).build())
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(query)
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        if (kind == OperationDefinition.Operation.SUBSCRIPTION) {
            Publisher<ExecutionResult> events = result.getData();
            assertThat(CollectingSubscriber.collect(events)).singleElement()
                    .satisfies(event -> assertSuccessfulData(event, expected));
        } else {
            assertSuccessfulData(result, expected);
        }
        assertThat(operation(capture).getOperation()).isEqualTo(kind);
        assertThat(operation(capture).getName()).isEqualTo(name);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("literalKinds")
    public void everyOperationLiteralReachesTheFetcherWithItsExpectedTypeAndValue(
            String label, String inputType, String token, Class<?> astType, Object expected) {
        ValidationCapture capture = new ValidationCapture();
        AtomicReference<Object> observed = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("echo", environment -> {
            observed.set(environment.getArgument("arg"));
            return "observed";
        })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("every-operation-literal-reaches-the-fetcher-with-its-expected-type-and-value-schema") + inputType + DOCUMENTS.text("every-operation-literal-reaches-the-fetcher-with-its-expected-type-and-value-schema-2"), wiring).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("every-operation-literal-reaches-the-fetcher-with-its-expected-type-and-value-query") + token + DOCUMENTS.text("request-block-string-normalizes-terminators-before-removing-indentation-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "observed"));
        assertThat(observed.get()).isEqualTo(expected);
        assertThat(firstField(operation(capture)).getArguments()).singleElement().satisfies(argument ->
                assertThat(argument.getValue()).isInstanceOf(astType));
    }

    @Test
    public void requestParsedFieldArgumentsReachTheFetcherWithIndependentTypes() {
        ValidationCapture capture = new ValidationCapture();
        AtomicReference<Map<String, Object>> observed = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("user", environment -> {
            observed.set(environment.getArguments());
            return "user";
        })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(
                DOCUMENTS.text("request-parsed-field-arguments-reach-the-fetcher-with-independent-types-schema"), wiring)
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-parsed-field-arguments-reach-the-fetcher-with-independent-types-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("user", "user"));
        assertThat(observed.get()).isEqualTo(Map.of("id", 10, "name", "homer", "admin", true, "floatValue", 3.04));
        assertThat(firstField(operation(capture)).getArguments())
                .<Class<?>>extracting(argument -> argument.getValue().getClass())
                .containsExactly(IntValue.class, StringValue.class, BooleanValue.class, FloatValue.class);
    }

    @Test
    public void requestIgnoredTokensKeepTheirKindAndLocation() {
        ValidationCapture capture = new ValidationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SIMPLE_SCHEMA, SIMPLE_WIRING).instrumentation(capture).build();
        ExecutionInput input = executionInput(DOCUMENTS.text("request-ignored-tokens-keep-their-kind-and-location-query"), builder -> builder.captureIgnoredChars(true));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("me", "me"));
        IgnoredChars fieldIgnored = firstField(operation(capture)).getIgnoredChars();
        assertThat(fieldIgnored.getLeft()).containsExactly(
                new IgnoredChar(",", COMMA, new SourceLocation(1, 2)),
                new IgnoredChar("\r", CR, new SourceLocation(1, 3)),
                new IgnoredChar(" ", SPACE, new SourceLocation(2, 1)));
        assertThat(fieldIgnored.getRight()).containsExactly(
                new IgnoredChar("\n", LF, new SourceLocation(2, 4)),
                new IgnoredChar("\t", TAB, new SourceLocation(3, 1)));
        assertThat(capture.getDocument().getIgnoredChars().getRight()).containsExactly(
                new IgnoredChar(" ", SPACE, new SourceLocation(3, 3)),
                new IgnoredChar(",", COMMA, new SourceLocation(3, 4)),
                new IgnoredChar("\n", LF, new SourceLocation(3, 5)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSurrogatePairs")
    public void malformedSurrogatesReturnTheExpectedRequestError(String label, String escape, String expected) {
        GraphQL graphQL = ContractSchema.graphQL(SIMPLE_SCHEMA, SIMPLE_WIRING);
        ExecutionInput input = executionInput(DOCUMENTS.text("malformed-surrogates-return-the-expected-request-error-query-template").formatted(escape),
                builder -> { });

        ExecutionResult result = graphQL.execute(input);

        InvalidSyntaxError error = assertSyntaxError(result, expected, new SourceLocation(3, 24));
        assertThat(error.getMessage()).isEqualTo(expected);
    }

    private static Stream<Arguments> validQueryShapes() {
        Map<String, Object> detail = Map.of("id", "id", "name", "name", "profilePic", "profilePic");
        return Stream.of(
                arguments("anonymous query", DOCUMENTS.text("valid-query-shapes-query"), Map.of(), Map.of("foo", "foo")),
                arguments("nested selection set", DOCUMENTS.text("valid-query-shapes-query-2"), Map.of(), Map.of("me", Map.of("name", "name"))),
                arguments("named query with variable definition", DOCUMENTS.text("valid-query-shapes-query-3"),
                        Map.of("devicePicSize", 24), Map.of("rootUser", Map.of("name", "name"))),
                arguments("fragment spread at two response paths", DOCUMENTS.text("valid-query-shapes-query-4"), Map.of(), Map.of("rootUser", Map.of("friends", List.of(detail), "mutualFriends", List.of(detail)))),
                arguments("boolean field directives", DOCUMENTS.text("valid-query-shapes-query-5"), Map.of(), Map.of("controlField", "controlField")),
                arguments("trailing comment", DOCUMENTS.text("valid-query-shapes-query-6"), Map.of(),
                        Map.of("profile", Map.of("firstNames", "firstNames", "lastNames", "lastNames", "frontDegree", "frontDegree"))),
                arguments("whitespace comma and BOM", DOCUMENTS.text("valid-query-shapes-query-7"), Map.of(), Map.of("foo", "foo")),
                arguments("fragment definition", DOCUMENTS.text("valid-query-shapes-query-8"), Map.of(),
                        Map.of("me", Map.of("name", "name"))));
    }

    private static Stream<Arguments> operationKinds() {
        return Stream.of(
                arguments("named mutation", DOCUMENTS.text("operation-kinds-query"),
                        OperationDefinition.Operation.MUTATION, "setName", Map.of("setName", Map.of("newName", "newName"))),
                arguments("named subscription", DOCUMENTS.text("operation-kinds-query-2"),
                        OperationDefinition.Operation.SUBSCRIPTION, "setName", Map.of("setName", Map.of("newName", "newName"))),
                arguments("anonymous mutation", DOCUMENTS.text("operation-kinds-query-3"), OperationDefinition.Operation.MUTATION, null, Map.of("m", "m")),
                arguments("anonymous subscription", DOCUMENTS.text("operation-kinds-query-4"), OperationDefinition.Operation.SUBSCRIPTION, null, Map.of("s", "s")));
    }

    private static Stream<Arguments> literalKinds() {
        return Stream.of(
                arguments("integer 11", "Int", "11", IntValue.class, 11),
                arguments("string", "String", "\"s\"", StringValue.class, "s"),
                arguments("boolean", "Boolean", "true", BooleanValue.class, true),
                arguments("integer", "Int", "666", IntValue.class, 666),
                arguments("float", "Float", "666.6", FloatValue.class, 666.6),
                arguments("array", "[String]", "[\"A\", \"B\", \"C\"]", ArrayValue.class, List.of("A", "B", "C")),
                arguments("object", "Data", DOCUMENTS.text("literal-kinds-query"), ObjectValue.class,
                        Map.of("string", "s", "integer", 1, "boolean", true)),
                arguments("nested object", "Data", DOCUMENTS.text("literal-kinds-query-2"), ObjectValue.class,
                        Map.of("integer", 1, "floatKey", 4.1, "string", "world", "subObject", Map.of("subKey", true))));
    }

    private static Stream<Arguments> invalidSurrogatePairs() {
        return Stream.of(
                arguments("missing trailing surrogate", "\\ud83c",
                        "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\ud83c' at line 3 column 24"),
                arguments("missing leading surrogate", "\\uDC00",
                        "Invalid unicode encountered. Trailing surrogate must be preceded with a leading surrogate. Offending token '\\uDC00' at line 3 column 24"));
    }

    private static Stream<Arguments> terminators() {
        return Stream.of(arguments("LF", "\n"), arguments("CR", "\r"), arguments("CRLF", "\r\n"));
    }

    private static Stream<Arguments> unicodeSeparators() {
        return Stream.of(arguments("U+2028", "\u2028"), arguments("U+2029", "\u2029"));
    }

    private static Stream<Arguments> lineErrors() {
        return Stream.concat(terminators().flatMap(row -> {
            String label = (String) row.get()[0];
            String terminator = (String) row.get()[1];
            return Stream.of(
                    arguments("syntax after " + label, DOCUMENTS.text("syntax-error-line-query-template").formatted(terminator), 2, 15),
                    arguments("lexer after " + label, DOCUMENTS.text("lexer-error-line-query-template").formatted(terminator), 2, 3),
                    arguments("EOF after " + label, DOCUMENTS.text("line-errors-query-3") + terminator, 2, 1),
                    arguments("block string after " + label, DOCUMENTS.text("block-string-error-line-query-template").formatted(terminator), 3, 3));
        }), Stream.of(
                arguments("mixed terminators", DOCUMENTS.text("line-errors-query-5"), 5, 3),
                arguments("CRLF across buffers", "#" + "a".repeat(4094) + DOCUMENTS.text("line-errors-query-6"), 2, 3),
                arguments("unignored U+2028", DOCUMENTS.text("line-errors-query-7"), 1, 8),
                arguments("unignored U+2029", DOCUMENTS.text("line-errors-query-8"), 1, 8),
                arguments("empty arguments on one line", DOCUMENTS.text("line-errors-query-9"), 1, 17),
                arguments("empty arguments before a line break", DOCUMENTS.text("line-errors-query-10"), 1, 17),
                arguments("empty arguments on second line", DOCUMENTS.text("line-errors-query-11"), 2, 8),
                arguments("missing argument delimiter", DOCUMENTS.text("line-errors-query-12"), 1, 40)));
    }

    private static Stream<Arguments> syntaxFailures() {
        Stream<Arguments> simple = Stream.of(
                arguments("shorthand description", DOCUMENTS.text("syntax-failures-query"), "Invalid syntax"),
                arguments("missing fractional digits", DOCUMENTS.text("syntax-failures-query-2"), "Invalid syntax"),
                arguments("invalid list variable type", DOCUMENTS.text("syntax-failures-query-3"), "Invalid syntax"),
                arguments("invalid mutation", DOCUMENTS.text("syntax-failures-query-4"), "Invalid syntax"),
                arguments("one extra closing brace", DOCUMENTS.text("syntax-failures-query-5"), "extra tokens"),
                arguments("many extra closing braces", DOCUMENTS.text("syntax-failures-query-6"), "extra tokens"),
                arguments("four quotes", DOCUMENTS.text("syntax-failures-query-7"), "Invalid syntax"),
                arguments("three quotes", DOCUMENTS.text("syntax-failures-query-8"), "Invalid syntax"),
                arguments("exponent in variable default", DOCUMENTS.text("syntax-failures-query-9"), "Invalid floating point value"),
                arguments("exponent in list default", DOCUMENTS.text("syntax-failures-query-10"), "Invalid floating point value"),
                arguments("exponent in argument", DOCUMENTS.text("syntax-failures-query-11"), "Invalid floating point value"));
        Stream<Arguments> malformedNumbers = Stream.of("00", "01", "123.", "123e", "123E", "01.23", "1.2e3.4", "1.23.4", "1.2e3e")
                .map(value -> arguments(value, DOCUMENTS.text("invalid-number-query-template").formatted(value), "Invalid syntax"));
        Stream<Arguments> malformedTypes = Stream.of("[String", "[[Int]", "![Foo]", "!Boolean", "[Int!", "[String]]")
                .map(type -> arguments(type, DOCUMENTS.text("invalid-variable-type-query-template").formatted(type), "Invalid syntax"));
        return Stream.concat(Stream.concat(simple, malformedNumbers), malformedTypes);
    }

    private static Stream<Arguments> redactionCases() {
        return Stream.of(
                arguments("lexer error", "\"\"\" scalar ComputerSaysNo",
                        "Invalid syntax with ANTLR error 'token recognition error at: '\"\"\" scalar ComputerSaysNo'' at line 1 column 1",
                        "Invalid syntax at line 1 column 1"),
                arguments("parser bail", DOCUMENTS.text("redaction-cases-query"),
                        "Invalid syntax with offending token '!' at line 3 column 31", "Invalid syntax at line 3 column 31"),
                arguments("unconsumed tokens", DOCUMENTS.text("redaction-cases-query-2"),
                        "Invalid syntax encountered. There are extra tokens in the text that have not been consumed. Offending token '}' at line 1 column 39",
                        "Invalid syntax encountered. There are extra tokens in the text that have not been consumed. Offending token at line 1 column 39"));
    }

    private static Stream<Arguments> numericLimits() {
        return Stream.of(
                arguments("integer at the default ceiling", 100, "9".repeat(100), "9".repeat(101)),
                arguments("decimal at the default ceiling", 100, "9".repeat(98) + ".0", "9".repeat(99) + ".0"),
                arguments("integer at the raised ceiling", 101, "9".repeat(101), "9".repeat(102)),
                arguments("decimal at the raised ceiling", 101, "9".repeat(99) + ".0", "9".repeat(100) + ".0"),
                arguments("large raised ceiling", 2000, "9".repeat(2000), "9".repeat(2001)),
                arguments("small integer ceiling", 5, "12345", "123456"),
                arguments("malformed exponent rejected during lexing", 5, "1e123", "1e" + "9".repeat(10_000) + "x"));
    }

    private static Stream<Arguments> defaultParserLimits() {
        return Stream.of(
                arguments("repeated tokens", DOCUMENTS.text("repeated-directive-query-template").formatted(DOCUMENTS.text("repeated-directive").repeat(10_000)), "parsing has been cancelled"),
                arguments("repeated whitespace", DOCUMENTS.text("repeated-directive-query-template").formatted(" ".repeat(300_000)), "parsing has been cancelled"),
                arguments("maximum rule depth", DOCUMENTS.text("deep-query-template")
                        .formatted(DOCUMENTS.text("nested-field-opening").repeat(10_000), DOCUMENTS.text("nested-field-closing").repeat(10_001)), "parsing has been cancelled"),
                arguments("maximum token count", DOCUMENTS.text("repeated-argument-query-template").formatted(DOCUMENTS.text("repeated-argument").repeat(10_000)), "parsing has been cancelled"),
                arguments("maximum operation characters", DOCUMENTS.text("long-operation-name-query-template").formatted("q".repeat(1_048_576)), "parsing has been cancelled"));
    }

    private static Stream<Arguments> raisedParserLimits() {
        return Stream.of(
                arguments("repeated tokens with a higher ceiling", DOCUMENTS.text("repeated-directive-query-template").formatted(DOCUMENTS.text("repeated-directive").repeat(10_000)),
                        (Consumer<ParserOptions.Builder>) builder -> builder.maxTokens(30_000)),
                arguments("repeated whitespace with a higher ceiling", DOCUMENTS.text("repeated-directive-query-template").formatted(" ".repeat(300_000)),
                        (Consumer<ParserOptions.Builder>) builder -> builder.maxWhitespaceTokens(Integer.MAX_VALUE)),
                arguments("large token within the character ceiling", DOCUMENTS.text("long-operation-name-query-template").formatted("q".repeat(900_000)),
                        (Consumer<ParserOptions.Builder>) builder -> { }));
    }

    private static Stream<Arguments> ignoredOperationNodes() {
        return DOCUMENTS.rows("ignored-character-templates").map(row -> arguments(row.text("node"), row.text("query")));
    }

    private static Stream<Arguments> variableTypeCases() {
        return Stream.of(
                arguments("String", "String", "String", "\"world\"", "world"),
                arguments("[String]", "[String]", "[String]", "[\"world\"]", List.of("world")),
                arguments("Boolean!", "Boolean!", "Boolean!", "true", true),
                arguments("[Int]!", "[Int]!", "[Int]!", "[7]", List.of(7)),
                arguments("[[String!]]", "[[String!]]", "[[String!]]", "[[\"world\"]]", List.of(List.of("world"))),
                arguments("Boolean !", "Boolean !", "Boolean!", "true", true),
                arguments("Boolean, !", "Boolean,  !", "Boolean!", "true", true),
                arguments("custom input type", "Foo", "Foo", "\"world\"", "world"));
    }

    private static String variableSchema(String expectedType) {
        String query = DOCUMENTS.text("field-with-variable-type-schema-template").formatted(expectedType);
        return expectedType.equals("Foo") ? DOCUMENTS.text("variable-schema-schema-2") + query : query;
    }

    private static RuntimeWiring variableWiring(String expectedType, RuntimeWiring wiring) {
        if (!expectedType.equals("Foo")) {
            return wiring;
        }
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("Foo")
                .coercing(graphql.Scalars.GraphQLString.getCoercing()).build();
        return wiring.transform(builder -> builder.scalar(scalar));
    }

    private static Stream<Arguments> requestStrings() {
        return Stream.of(
                arguments("escaped line terminators", "\"\\r\\n\"", "\r\n"),
                arguments("escaped triple quote", "\"\"\"\\\"\"\"\"\"\"", "\"\"\""),
                arguments("multiline block string", "\"\"\"triple\nstring\"\"\"", "triple\nstring"),
                arguments("escaped triple quote among ordinary quotes", "\"\"\"edge cases \\\"\"\" \"\" \" \\\"\" \\\" edge cases\"\"\"",
                        "edge cases \"\"\" \"\" \" \\\"\" \\\" edge cases"),
                arguments("braced unicode", "\"\\u{1F37A}\"", "🍺"),
                arguments("surrogate pair", "\"\\uD83C\\uDF7A\"", "🍺"));
    }

    private static ExecutionInput executionInput(String query, Consumer<ParserOptions.Builder> customize) {
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(customize);
        return ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH)
                .graphQLContext(context -> context.put(ParserOptions.class, options)).build();
    }

    private static InvalidSyntaxError assertSyntaxError(ExecutionResult result, String message, SourceLocation location) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOf(InvalidSyntaxError.class);
        InvalidSyntaxError error = (InvalidSyntaxError) result.getErrors().get(0);
        assertThat(error.getMessage()).contains(message);
        if (location != null) {
            assertThat(error.getLocations()).containsExactly(location);
        }
        return error;
    }

    private static OperationDefinition operation(ValidationCapture capture) {
        assertThat(capture.getDocument()).isNotNull();
        return capture.getDocument().getDefinitionsOfType(OperationDefinition.class).get(0);
    }

    private static Field firstField(OperationDefinition operation) {
        return operation.getSelectionSet().getSelectionsOfType(Field.class).get(0);
    }

    private static String ignored(List<IgnoredChar> chars) {
        StringJoiner joined = new StringJoiner("");
        chars.forEach(character -> joined.add(character.getValue()));
        return joined.toString();
    }

    private static Node<?> findNode(Node<?> node, String type) {
        if (node.getClass().getSimpleName().equals(type)) {
            return node;
        }
        for (Node<?> child : node.getChildren()) {
            Node<?> found = findNode(child, type);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}

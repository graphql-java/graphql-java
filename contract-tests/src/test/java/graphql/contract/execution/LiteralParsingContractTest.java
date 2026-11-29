package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.NumericLiteralTextCoercing;
import graphql.language.SourceLocation;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class LiteralParsingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/literal-parsing-documents.yaml");
    private static final GraphQL GRAPHQL = ContractSchema.graphQL(DOCUMENTS.text("graphql"), RuntimeWiring.newRuntimeWiring()
            .scalar(GraphQLScalarType.newScalar().name("NumberLiteral").coercing(new NumericLiteralTextCoercing()).build())
            .type("Query", query -> query
                    .dataFetcher("f", environment -> environment.getArgument("arg"))
                    .dataFetcher("number", environment -> environment.getArgument("input")))
            .build());
    private static final String EMOJI_PREFIX = DOCUMENTS.text("emoji-prefix");

    @ParameterizedTest(name = "{0}")
    @MethodSource("requestLimits")
    public void requestLimitsRejectOversizedOperationDocuments(String scenario, String query,
            Consumer<ParserOptions.Builder> setting, String diagnostic) {
        ExecutionInput input = request(query, setting);

        ExecutionResult result = GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class,
                error -> assertThat(error.getMessage()).contains(diagnostic));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("oversizedNumbers")
    public void requestRejectsNumericTokensLongerThanTheConfiguredLimit(String scenario, String literal, int limit) {
        ExecutionInput input = request(DOCUMENTS.text("request-rejects-numeric-tokens-longer-than-the-configured-limit-query-template").formatted(literal),
                options -> options.maxNumericLiteralCharacters(limit));

        ExecutionResult result = GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
            assertThat(error.getMessage()).contains(String.format(Locale.ENGLISH, "more than %,d characters", limit));
            assertThat(error.getLocations()).containsExactly(new SourceLocation(2, 17));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("atLimitNumbers")
    public void exactCharacterLimitStillAllowsNumericArguments(String scenario, String literal, int limit, String expected) {
        ExecutionInput input = request(DOCUMENTS.text("exact-character-limit-still-allows-numeric-arguments-query-template").formatted(literal), options -> options.maxNumericLiteralCharacters(limit));

        ExecutionResult result = GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("number", expected));
    }

    @Test
    public void numericCharacterLimitAppliesSeparatelyToEachToken() {
        String positive = "9".repeat(600);
        String negative = "-" + "9".repeat(599);
        ExecutionInput input = request(DOCUMENTS.text("two-numeric-literals-query-template").formatted(positive, negative),
                options -> options.maxNumericLiteralCharacters(600));

        ExecutionResult result = GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("left", positive, "right", negative));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("quotedStrings")
    public void stringParsingPreservesTheValuePassedToTheFetcher(String scenario, String literal, String expected) {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("string-parsing-preserves-the-value-passed-to-the-fetcher-query") + literal + DOCUMENTS.text("string-parsing-preserves-the-value-passed-to-the-fetcher-query-2")).build();

        ExecutionResult result = GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("f", expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedUnicode")
    public void malformedUnicodeRejectsTheRequestAtTheLiteral(String scenario, String literal, String diagnostic) {
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("string-parsing-preserves-the-value-passed-to-the-fetcher-query") + literal + DOCUMENTS.text("string-parsing-preserves-the-value-passed-to-the-fetcher-query-2")).locale(Locale.ENGLISH).build();

        ExecutionResult result = GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
            assertThat(error.getMessage()).contains(diagnostic);
            assertThat(error.getLocations()).singleElement().satisfies(location -> {
                assertThat(location.getLine()).isEqualTo(1);
                assertThat(location.getColumn()).isGreaterThanOrEqualTo(10);
            });
        });
    }

    @ParameterizedTest(name = "high surrogate at {0}")
    @ValueSource(ints = {4085, 4086, 4087, 4088, 4089, 4090, 4091, 4092, 4093, 4094, 4095, 4096, 4097, 4098, 4099, 4100})
    public void astralCharacterSurvivesEveryOffsetAroundTheReadBoundary(int highSurrogateIndex) {
        String argument = "a".repeat(highSurrogateIndex - EMOJI_PREFIX.length()) + "😀";
        ExecutionInput input = ExecutionInput.newExecutionInput(EMOJI_PREFIX + argument + DOCUMENTS.text("astral-character-survives-every-offset-around-the-read-boundary-query")).build();

        ExecutionResult result = GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("f", argument));
    }

    @Test
    public void unpairedHighSurrogateAtEndOfRequestReturnsSyntaxError() {
        String query = EMOJI_PREFIX + "a".repeat(4080) + (char) 0xD83D;
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = GRAPHQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOf(InvalidSyntaxError.class);
    }

    @Test
    public void legalDocumentAtTheTokenLimitsReachesTheFetcher() {
        ExecutionInput input = request(DOCUMENTS.text("legal-document-at-the-token-limits-reaches-the-fetcher-query"), options -> options.maxTokens(1000).maxWhitespaceTokens(200_000));

        ExecutionResult result = GRAPHQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
    }

    private static Stream<Arguments> requestLimits() {
        return Stream.of(
                Arguments.of("character limit", DOCUMENTS.text("request-limits-query"),
                        (Consumer<ParserOptions.Builder>) options -> options.maxCharacters(5), "More than 5 characters"),
                Arguments.of("whitespace token limit", DOCUMENTS.text("repeated-selection-query-template").formatted(" ".repeat(1000)),
                        (Consumer<ParserOptions.Builder>) options -> options.maxWhitespaceTokens(1000), "whitespace"),
                Arguments.of("grammar token limit", DOCUMENTS.text("repeated-selection-query-template").formatted(DOCUMENTS.text("repeated-field").repeat(1000)),
                        (Consumer<ParserOptions.Builder>) options -> options.maxTokens(1000), "1,000 'grammar' tokens"));
    }

    private static Stream<Arguments> oversizedNumbers() {
        return Stream.of(
                Arguments.of("101 digits", "9".repeat(101), 100),
                Arguments.of("2001 digits", "9".repeat(2001), 2000),
                Arguments.of("sign counts toward limit", "-" + "9".repeat(2000), 2000),
                Arguments.of("decimal and exponent", "9".repeat(800) + "." + "9".repeat(800) + "e+" + "9".repeat(398), 2000),
                Arguments.of("exponent with trailing letter", "1e" + "9".repeat(1999) + "x", 2000),
                Arguments.of("10000 digits", "9".repeat(10_000), 2000),
                Arguments.of("negative integer", "-1", 1),
                Arguments.of("zero with zero limit", "0", 0),
                Arguments.of("nine with zero limit", "9", 0),
                Arguments.of("fractional literal", "0.1", 2),
                Arguments.of("positive exponent", "1e+2", 3));
    }

    private static Stream<Arguments> atLimitNumbers() {
        String decimal = "9".repeat(500) + "." + "9".repeat(500);
        return Stream.of(
                Arguments.of("zero", "0", 1, "0"),
                Arguments.of("nine", "9", 1, "9"),
                Arguments.of("negative zero", "-0", 2, "0"),
                Arguments.of("negative one", "-1", 2, "-1"),
                Arguments.of("exponent", "1e+2", 4, "100"),
                Arguments.of("decimal punctuation", decimal, 1001, decimal));
    }

    private static ExecutionInput request(String query, Consumer<ParserOptions.Builder> setting) {
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(setting);
        return ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH)
                .graphQLContext(context -> context.put(ParserOptions.class, options)).build();
    }

    private static String block(String value) {
        return "\"\"\"" + value + "\"\"\"";
    }

    private static Stream<Arguments> quotedStrings() {
        return Stream.of(
                Arguments.of("triple quote with literal escape sequences", block("| inner quoted \\\"\"\" part but with all others left as they are \\n with slash escaped chars \\b\\ud83c\\udf7a\\r\\t\\n |"), "| inner quoted \"\"\" part but with all others left as they are \\n with slash escaped chars \\b\\ud83c\\udf7a\\r\\t\\n |"),
                Arguments.of("leading and trailing empty lines", block("\n\n    Hello,\n      World!\n\n    Yours,\n      GraphQL.\n\n"), "Hello,\n  World!\n\nYours,\n  GraphQL."),
                Arguments.of("leading and trailing whitespace lines", block("  \n        \n    Hello,\n      World!\n\n    Yours,\n      GraphQL.\n        \n  "), "Hello,\n  World!\n\nYours,\n  GraphQL."),
                Arguments.of("first line indentation", block("    Hello,\n      World!\n\n    Yours,\n      GraphQL."), "    Hello,\n  World!\n\nYours,\n  GraphQL."),
                Arguments.of("trailing whitespace", block("               \n    Hello,     \n      World!   \n               \n    Yours,     \n      GraphQL. \n               "), "Hello,     \n  World!   \n           \nYours,     \n  GraphQL. "),
                Arguments.of("single character before a space", block("L1\nL 2\nL 3"), "L1\nL 2\nL 3"),
                Arguments.of("20000 leading and trailing blank lines", block("\n".repeat(20_000) + "    value" + "\n  ".repeat(20_000)), "value"),
                Arguments.of("parsing beer stein as escaped unicode", "\"\\u{1F37A} hello\"", "🍺 hello"),
                Arguments.of("parsing beer stein without escaping", "\"🍺 hello\"", "🍺 hello"),
                Arguments.of("valid surrogate pair - leading code with braces", "\"hello \\u{d83c}\\udf7a\"", "hello 🍺"),
                Arguments.of("valid surrogate pair - trailing code with braces", "\"hello \\ud83c\\u{df7a}\"", "hello 🍺"),
                Arguments.of("valid surrogate pair - leading and trailing code with braces", "\"hello \\u{d83c}\\u{df7a}\"", "hello 🍺"));
    }

    private static Stream<Arguments> malformedUnicode() {
        return Stream.of(
                Arguments.of("invalid surrogate pair - no trailing value", "\"\\uD83D hello\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\uD83D'"),
                Arguments.of("invalid surrogate pair - end of string", "\"\\uD83D\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\uD83D'"),
                Arguments.of("invalid surrogate pair - invalid trailing value", "\"\\uD83D\\uDBFF\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\uDBFF'"),
                Arguments.of("invalid surrogate pair - no leading value", "\"\\uDC00\"", "Invalid unicode encountered. Trailing surrogate must be preceded with a leading surrogate. Offending token '\\uDC00'"),
                Arguments.of("invalid surrogate pair - invalid leading value", "\"\\uD700\\uDC00\"", "Invalid unicode encountered. Trailing surrogate must be preceded with a leading surrogate. Offending token '\\uDC00'"),
                Arguments.of("invalid surrogate pair - leading code with only \\ at end of string", "\"hello \\u{d83c}\\\"", "token recognition error at:"),
                Arguments.of("invalid surrogate pair - leading code with only \\u at end of string", "\"hello \\u{d83c}\\u\"", "token recognition error at:"),
                Arguments.of("invalid surrogate pair - trailing code without closing brace", "\"hello \\u{d83c}\\u{df7a\"", "token recognition error at:"),
                Arguments.of("invalid surrogate pair - invalid trailing code without unicode escape 1", "\"hello \\u{d83c}{df7a}\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\u{d83c}'"),
                Arguments.of("invalid surrogate pair - invalid trailing code without unicode escape 2", "\"hello \\u{d83c}df7a\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\u{d83c}'"),
                Arguments.of("invalid surrogate pair - invalid leading code", "\"hello d83c\\u{df7a}\"", "Invalid unicode encountered. Trailing surrogate must be preceded with a leading surrogate. Offending token '\\u{df7a}'"),
                Arguments.of("invalid surrogate pair - invalid leading value with braces", "\"\\u{5B57}\\uDC00\"", "Invalid unicode encountered. Trailing surrogate must be preceded with a leading surrogate. Offending token '\\uDC00'"),
                Arguments.of("invalid surrogate pair - invalid trailing value with braces", "\"\\uD83D\\u{DBFF}\"", "Invalid unicode encountered. Leading surrogate must be followed by a trailing surrogate. Offending token '\\u{DBFF}'"),
                Arguments.of("invalid unicode code point - value is too high", "\"\\u{fffffff}\"", "Invalid unicode encountered. Not a valid code point. Offending token '\\u{fffffff}'"),
                Arguments.of("invalid unicode code point - braced hex value overflows int", "\"\\u{fffffffff}\"", "Invalid unicode encountered. Not a valid hex digits string. Offending token '\\u{fffffffff}'"),
                Arguments.of("invalid surrogate pair - trailing braced hex value overflows int", "\"\\uD83D\\u{fffffffff}\"", "Invalid unicode encountered. Not a valid hex digits string. Offending token '\\u{fffffffff}'"));
    }
}

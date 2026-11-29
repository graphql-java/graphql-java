package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.IgnoredChars;
import graphql.language.ObjectTypeDefinition;
import graphql.language.SourceLocation;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import graphql.parser.exceptions.ParseCancelledTooManyNumericLiteralCharactersException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class SchemaSourceParsingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-source-parsing-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("numericLimitLocales")
    public void schemaNumericLimitReportsSourceAndLocale(String label, Locale locale, String message) {
        MultiSourceReader source = MultiSourceReader.newMultiSourceReader()
                .string(DOCUMENTS.text("schema-numeric-limit-reports-source-and-locale-schema"), "query.graphqls")
                .string(DOCUMENTS.text("schema-numeric-limit-reports-source-and-locale-schema-2") + "9".repeat(101) + "\n}\n", "filter.graphqls").build();
        ParserEnvironment environment = ParserEnvironment.newParserEnvironment().document(source)
                .parserOptions(ParserOptions.getDefaultSdlParserOptions()).locale(locale).build();

        Throwable failure = null;
        try {
            Parser.parse(environment);
        } catch (ParseCancelledTooManyNumericLiteralCharactersException rejected) {
            failure = rejected;
        }

        assertThat(failure).isInstanceOfSatisfying(ParseCancelledTooManyNumericLiteralCharactersException.class, error -> {
            assertThat(error.getLocation()).isEqualTo(new SourceLocation(2, 17, "filter.graphqls"));
            assertThat(error.getMessage()).contains(message);
            assertThat(error.getOffendingToken()).isNull();
        });
    }

    private static Stream<Arguments> numericLimitLocales() {
        return Stream.of(arguments("Spock 2716", Locale.ENGLISH, "more than 100 characters"),
                arguments("Spock 2717", Locale.GERMAN, "mehr als 100 Zeichen"));
    }

    @Test
    public void explicitAndDefaultParserOptionsControlIgnoredCharacterCapture() {
        ParserOptions previous = ParserOptions.getDefaultParserOptions();
        String sdl = DOCUMENTS.text("explicit-and-default-parser-options-control-ignored-character-capture-schema");
        ParserOptions disabled = previous.transform(options -> options.captureIgnoredChars(false));
        ParserOptions enabled = previous.transform(options -> options.captureIgnoredChars(true));

        try {
            ParserOptions.setDefaultParserOptions(disabled);
            assertThat(parseType(sdl, disabled).getIgnoredChars()).isSameAs(IgnoredChars.EMPTY);
            assertThat(parseType(sdl, null).getIgnoredChars()).isSameAs(IgnoredChars.EMPTY);

            assertCapturedChars(parseType(sdl, enabled));
            ParserOptions.setDefaultParserOptions(enabled);
            assertCapturedChars(parseType(sdl, null));
        } finally {
            ParserOptions.setDefaultParserOptions(previous);
        }
    }

    private static ObjectTypeDefinition parseType(String sdl, ParserOptions options) {
        Parser parser = new Parser();
        if (options == null) {
            return parser.parseDocument(sdl).getDefinitionsOfType(ObjectTypeDefinition.class).get(0);
        }
        return parser.parseDocument(ParserEnvironment.newParserEnvironment().document(sdl).parserOptions(options).build())
                .getDefinitionsOfType(ObjectTypeDefinition.class).get(0);
    }

    private static void assertCapturedChars(ObjectTypeDefinition type) {
        assertThat(type.getIgnoredChars().getLeft()).isNotEmpty();
        assertThat(type.getIgnoredChars().getRight()).isNotEmpty();
    }
}

package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.AstPrinter;
import graphql.language.Document;
import graphql.language.Node;
import graphql.language.StringValue;
import graphql.parser.Parser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.StringWriter;
import java.nio.CharBuffer;
import java.util.Locale;
import java.util.stream.Stream;

import static graphql.language.AstPrinter.printAst;
import static graphql.language.AstPrinter.printAstCompact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationAstPrintingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/operation-ast-printing-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("printingCases")
    public void printsExecutableDocuments(String label, ContractFixture fixture) {
        Document document = Parser.parse(fixture.text("source"));

        String printed = printAst(document);
        String compact = printAstCompact(document);

        assertPrintedForm(printed, fixture.text("printed"));
        assertPrintedForm(compact, fixture.text("compact"));
    }

    private static void assertPrintedForm(String actual, String expected) {
        if (expected.isEmpty()) {
            return;
        }
        assertThat(actual).isEqualTo(expected);
        assertThat(Parser.parse(actual).getDefinitions()).isNotEmpty();
    }

    private static Stream<Arguments> printingCases() throws Exception {
        ContractFixture root = ContractFixture.read("/graphql/contract/misc/operation-ast-printing.yaml");
        return root.rows("cases").map(row -> arguments("Spock " + row.text("id"), row));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("stringLiterals")
    public void escapesStringValues(String label, String value, String expected) {
        StringValue literal = StringValue.of(value);

        String printed = printAstCompact(literal);

        assertThat(printed).isEqualTo(expected);
    }

    private static Stream<Arguments> stringLiterals() {
        return Stream.of(
                arguments("Spock 2025", "VALUE", "\"VALUE\""),
                arguments("Spock 2026", "VA\n\t\f\n\b\\LUE", "\"VA\\n\\t\\f\\n\\b\\\\LUE\""),
                arguments("Spock 2027", "VA\\L\"UE", "\"VA\\\\L\\\"UE\""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("printerOutputs")
    public void writesToTheSuppliedAppendable(String label, Appendable output) {
        Node<?> node = Parser.parse(DOCUMENTS.text("writes-to-the-supplied-appendable-schema")).getDefinitions().get(0);

        AstPrinter.printAstTo(node, output);

        if (output instanceof CharBuffer buffer) {
            buffer.flip();
        }
        assertThat(output.toString()).isEqualTo(DOCUMENTS.text("writes-to-the-supplied-appendable-schema-2"));
    }

    private static Stream<Arguments> printerOutputs() {
        return Stream.of(
                arguments("Spock 2033", new StringBuilder()),
                arguments("Spock 2034", new StringWriter()),
                arguments("Spock 2035", CharBuffer.allocate(100)));
    }

    @Test
    public void operationKeywordsDoNotChangeWithTheDefaultLocale() {
        Locale original = Locale.getDefault();
        Document document = Parser.parse(DOCUMENTS.text("operation-keywords-do-not-change-with-the-default-locale-query"));

        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            String printed = printAst(document);

            assertThat(printed).contains("mutation M", "subscription S");
            assertThat(Parser.parse(printed).getDefinitions()).hasSize(2);
        } finally {
            Locale.setDefault(original);
        }
    }
}

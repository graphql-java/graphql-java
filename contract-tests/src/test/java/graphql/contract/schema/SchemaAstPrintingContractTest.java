package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.AstPrinter;
import graphql.language.AstSorter;
import graphql.language.DirectiveDefinition;
import graphql.language.Document;
import graphql.language.Node;
import graphql.language.PrettyAstPrinter;
import graphql.language.PrettyAstPrinter.PrettyPrinterOptions;
import graphql.language.PrettyAstPrinter.PrettyPrinterOptions.IndentType;
import graphql.parser.Parser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaAstPrintingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-ast-printing-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("prettyDocuments")
    public void prettyPrintingPreservesSchemaComments(String label, ContractFixture fixture) {
        String source = fixture.text("source");
        PrettyPrinterOptions options = fixture.flag("tabs")
                ? PrettyPrinterOptions.builder().indentType(IndentType.TAB).indentWith(1).build()
                : PrettyPrinterOptions.defaultOptions();

        String actual = PrettyAstPrinter.print(source, options);

        assertThat(actual).isEqualTo(fixture.text("expected"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("canonicalDocuments")
    public void canonicalPrintingPreservesSchemaDefinitions(String label, ContractFixture fixture) {
        Document document = Parser.parse(fixture.text("source"));
        int index = fixture.integer("definition");
        Node<?> selected = index < 0 ? document : document.getDefinitions().get(index);

        String actual = switch (fixture.text("mode")) {
            case "normal" -> AstPrinter.printAst(selected);
            case "compact" -> AstPrinter.printAstCompact(selected);
            case "sorted" -> AstPrinter.printAst(new AstSorter().sort(document));
            default -> throw new IllegalArgumentException("Unknown printing mode");
        };

        assertThat(actual).isEqualTo(fixture.text("expected"));
        assertThat(Parser.parse(actual).getDefinitions()).hasSize(index < 0 ? document.getDefinitions().size() : 1);
    }

    @Test
    public void compactDirectiveDefinitionsRetainRepeatabilityAndLocations() {
        Document document = Parser.parse(DOCUMENTS.text("compact-directive-definitions-retain-repeatability-and-locations-schema"));

        assertThat(document.getDefinitionsOfType(DirectiveDefinition.class))
                .extracting(AstPrinter::printAstCompact)
                .containsExactly(DOCUMENTS.text("compact-directive-definitions-retain-repeatability-and-locations-schema-2"), DOCUMENTS.text("compact-directive-definitions-retain-repeatability-and-locations-schema-3"));
    }

    public static Stream<Arguments> prettyDocuments() throws Exception {
        return fixtures("/graphql/contract/schema/pretty-sdl-cases.yaml");
    }

    public static Stream<Arguments> canonicalDocuments() throws Exception {
        return fixtures("/graphql/contract/schema/ast-sdl-cases.yaml");
    }

    private static Stream<Arguments> fixtures(String resource) throws Exception {
        return ContractFixture.read(resource).rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }
}

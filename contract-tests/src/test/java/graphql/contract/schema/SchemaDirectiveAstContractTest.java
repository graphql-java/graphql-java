package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.AstPrinter;
import graphql.language.AstSorter;
import graphql.language.Directive;
import graphql.language.DirectiveDefinition;
import graphql.language.DirectiveExtensionDefinition;
import graphql.language.DirectiveLocation;
import graphql.language.Document;
import graphql.language.NodeChildrenContainer;
import graphql.language.PrettyAstPrinter;
import graphql.language.SDLExtensionDefinition;
import graphql.parser.Parser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDirectiveAstContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-directive-ast-documents.yaml");
    @Test
    public void parsingAppliedDirectivesPreservesDefinitionAndExtension() {
        Document document = Parser.parse(DOCUMENTS.text("parsing-applied-directives-preserves-definition-and-extension-schema"));
        DirectiveDefinition definition = (DirectiveDefinition) document.getDefinitions().get(1);
        DirectiveExtensionDefinition extension = (DirectiveExtensionDefinition) document.getDefinitions().get(2);

        assertThat(definition.getDirectives()).extracting(Directive::getName).containsExactly("tag");
        assertThat(definition.isRepeatable()).isTrue();
        assertThat(extension.getDirectives()).extracting(Directive::getName).containsExactly("tag");
        assertThat(AstPrinter.printAstCompact(definition))
                .isEqualTo(DOCUMENTS.text("parsing-applied-directives-preserves-definition-and-extension-schema-2"));
        assertThat(AstPrinter.printAstCompact(extension)).isEqualTo(DOCUMENTS.text("parsing-applied-directives-preserves-definition-and-extension-schema-3"));
    }

    @Test
    public void copyingAndReplacingChildrenPreservesAssignedDirectiveOrder() {
        Directive first = Directive.newDirective().name("first").build();
        Directive second = Directive.newDirective().name("second").build();
        DirectiveDefinition definition = DirectiveDefinition.newDirectiveDefinition().name("target")
                .directive(first).directive(second)
                .directiveLocation(DirectiveLocation.newDirectiveLocation().name("FIELD_DEFINITION").build()).build();
        NodeChildrenContainer replacement = NodeChildrenContainer.newNodeChildrenContainer()
                .children(DirectiveDefinition.CHILD_INPUT_VALUE_DEFINITIONS, definition.getInputValueDefinitions())
                .children(DirectiveDefinition.CHILD_DIRECTIVES, List.of(second, first))
                .children(DirectiveDefinition.CHILD_DIRECTIVE_LOCATION, definition.getDirectiveLocations()).build();

        assertThat(definition.deepCopy().getDirectives()).extracting(Directive::getName).containsExactly("first", "second");
        assertThat(definition.transform(builder -> builder.directives(List.of(second, first))).getDirectives())
                .extracting(Directive::getName).containsExactly("second", "first");
        assertThat(definition.withNewChildren(replacement).getDirectives()).extracting(Directive::getName)
                .containsExactly("second", "first");
    }

    @Test
    public void transformingAnAppliedDirectiveExtensionKeepsItsExtensionType() {
        DirectiveExtensionDefinition extension = DirectiveExtensionDefinition.newDirectiveExtensionDefinition().name("target")
                .directive(Directive.newDirective().name("first").build()).build();

        DirectiveExtensionDefinition transformed = extension.transformExtension(builder ->
                builder.directive(Directive.newDirective().name("second").build()));

        assertThat(transformed).isInstanceOf(SDLExtensionDefinition.class);
        assertThat(transformed.getDirectives()).extracting(Directive::getName).containsExactly("first", "second");
        assertThat(transformed.deepCopy()).isInstanceOf(DirectiveExtensionDefinition.class);
    }

    @Test
    public void prettyPrintingSeparatesAppliedDirectivesFromArguments() {
        String definition = DOCUMENTS.text("pretty-printing-separates-applied-directives-from-arguments-schema");
        String extension = DOCUMENTS.text("pretty-printing-separates-applied-directives-from-arguments-schema-2");
        PrettyAstPrinter.PrettyPrinterOptions options = PrettyAstPrinter.PrettyPrinterOptions.defaultOptions();

        assertThat(PrettyAstPrinter.print(definition, options).trim()).isEqualTo(definition);
        assertThat(PrettyAstPrinter.print(extension, options).trim()).isEqualTo(extension);
    }

    @Test
    public void sortingAppliedDirectivesOnDirectiveExtensions() {
        Document document = Parser.parse(DOCUMENTS.text("pretty-printing-separates-applied-directives-from-arguments-schema-2"));

        Document sorted = new AstSorter().sort(document);

        assertThat(sorted.getDefinitionsOfType(DirectiveExtensionDefinition.class)).singleElement()
                .satisfies(extension -> assertThat(extension.getDirectives()).extracting(Directive::getName)
                        .containsExactly("a", "z"));
    }
}

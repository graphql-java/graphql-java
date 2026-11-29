package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.AstFixtureNodes;
import graphql.contract.helper.AstVisitorFallback;
import graphql.contract.helper.ContractFixture;
import graphql.language.Document;
import graphql.language.Node;
import graphql.parser.Parser;
import graphql.util.DefaultTraverserContext;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationAstVisitorContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/operation-ast-visitor-documents.yaml");
    private static final Document DOCUMENT = Parser.parse(DOCUMENTS.text("document"));

    @ParameterizedTest(name = "{0}")
    @MethodSource("fallbackCases")
    public void delegatesToTheExpectedVisitorCallback(String label, String kind, String entryPoint, String fallback) {
        Node<?> node = AstFixtureNodes.firstOfKind(DOCUMENT, kind);
        TraverserContext<Node> context = DefaultTraverserContext.simple(node);
        AstVisitorFallback visitor = new AstVisitorFallback(fallback);

        TraversalControl control = visitor.visit(node, context, entryPoint);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getInvocation()).isEqualTo(fallback);
        assertThat(visitor.getVisited()).isSameAs(node);
        assertThat(visitor.getVisitedContext()).isSameAs(context);
        assertThat(visitor.getInvocations()).isEqualTo(1);
    }

    private static Stream<Arguments> fallbackCases() {
        return Stream.of(
                arguments("Spock 2148", "Field", "Field", "selection"),
                arguments("Spock 2149", "FragmentSpread", "FragmentSpread", "selection"),
                arguments("Spock 2150", "InlineFragment", "InlineFragment", "selection"),
                arguments("Spock 2151", "FloatValue", "FloatValue", "value"),
                arguments("Spock 2152", "ArrayValue", "ArrayValue", "value"),
                arguments("Spock 2153", "IntValue", "IntValue", "value"),
                arguments("Spock 2154", "BooleanValue", "BooleanValue", "value"),
                arguments("Spock 2155", "NullValue", "NullValue", "value"),
                arguments("Spock 2156", "ObjectValue", "ObjectValue", "value"),
                arguments("Spock 2157", "VariableReference", "VariableReference", "value"),
                arguments("Spock 2158", "EnumValue", "EnumValue", "value"),
                arguments("Spock 2159", "StringValue", "StringValue", "value"),
                arguments("Spock 2160", "OperationDefinition", "OperationDefinition", "definition"),
                arguments("Spock 2161", "FragmentDefinition", "FragmentDefinition", "definition"),
                arguments("Spock 2170", "NonNullType", "NonNullType", "type"),
                arguments("Spock 2171", "ListType", "ListType", "type"),
                arguments("Spock 2172", "TypeName", "TypeName", "type"),
                arguments("Spock 2173", "Argument", "Argument", "node"),
                arguments("Spock 2174", "Directive", "Directive", "node"),
                arguments("Spock 2176", "Document", "Document", "node"),
                arguments("Spock 2181", "ObjectField", "ObjectField", "node"),
                arguments("Spock 2184", "SelectionSet", "SelectionSet", "node"),
                arguments("Spock 2185", "VariableDefinition", "VariableDefinition", "node"),
                arguments("Spock 2186", "StringValue", "Value", "node"),
                arguments("Spock 2187", "OperationDefinition", "Definition", "node"),
                arguments("Spock 2189", "Field", "Selection", "node"),
                arguments("Spock 2190", "NonNullType", "Type", "node"));
    }
}

package graphql.contract.schema;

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
public class SchemaAstVisitorContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-ast-visitor-documents.yaml");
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
                arguments("Spock 2162", "DirectiveDefinition", "DirectiveDefinition", "definition"),
                arguments("Spock 2163", "SchemaDefinition", "SchemaDefinition", "definition"),
                arguments("Spock 2164", "UnionTypeDefinition", "UnionTypeDefinition", "type definition"),
                arguments("Spock 2165", "InputObjectTypeDefinition", "InputObjectTypeDefinition", "type definition"),
                arguments("Spock 2166", "ScalarTypeDefinition", "ScalarTypeDefinition", "type definition"),
                arguments("Spock 2167", "InterfaceTypeDefinition", "InterfaceTypeDefinition", "type definition"),
                arguments("Spock 2168", "EnumTypeDefinition", "EnumTypeDefinition", "type definition"),
                arguments("Spock 2169", "ObjectTypeDefinition", "ObjectTypeDefinition", "type definition"),
                arguments("Spock 2175", "DirectiveLocation", "DirectiveLocation", "node"),
                arguments("Spock 2177", "EnumValueDefinition", "EnumValueDefinition", "node"),
                arguments("Spock 2178", "FieldDefinition", "FieldDefinition", "node"),
                arguments("Spock 2179", "InputValueDefinition", "InputValueDefinition", "node"),
                arguments("Spock 2180", "InputValueDefinition", "InputValueDefinition", "node"),
                arguments("Spock 2182", "OperationTypeDefinition", "OperationTypeDefinition", "node"),
                arguments("Spock 2183", "OperationTypeDefinition", "OperationTypeDefinition", "node"),
                arguments("Spock 2188", "UnionTypeDefinition", "TypeDefinition", "node"));
    }
}

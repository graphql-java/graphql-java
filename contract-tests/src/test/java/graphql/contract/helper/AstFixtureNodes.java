package graphql.contract.helper;

import graphql.Internal;
import graphql.language.Node;

import java.util.stream.Stream;

@Internal
public final class AstFixtureNodes {
    private AstFixtureNodes() {
    }

    public static Stream<Node<?>> astNodes(Node<?> root) {
        Stream<Node<?>> children = root.getChildren().stream().flatMap(AstFixtureNodes::astNodes);
        return Stream.concat(Stream.of(root), children);
    }

    public static Node<?> firstOfKind(Node<?> root, String kind) {
        return astNodes(root).filter(node -> node.getClass().getSimpleName().equals(kind)).findFirst().orElseThrow();
    }
}

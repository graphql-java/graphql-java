package graphql.contract.helper;

import graphql.Internal;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import java.util.function.BiConsumer;

@Internal
public final class AstTraversalVisitor extends NodeVisitorStub {
    private final BiConsumer<Node<?>, TraverserContext<Node>> callback;

    public AstTraversalVisitor(BiConsumer<Node<?>, TraverserContext<Node>> callback) {
        this.callback = callback;
    }

    @Override
    public TraversalControl visitNode(Node node, TraverserContext<Node> context) {
        callback.accept(node, context);
        return TraversalControl.CONTINUE;
    }
}

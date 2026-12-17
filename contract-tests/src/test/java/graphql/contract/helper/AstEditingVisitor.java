package graphql.contract.helper;

import graphql.Internal;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import java.util.function.BiConsumer;

@Internal
public final class AstEditingVisitor extends NodeVisitorStub {
    private final BiConsumer<Node<?>, TraverserContext<Node>> edit;

    public AstEditingVisitor(BiConsumer<Node<?>, TraverserContext<Node>> edit) {
        this.edit = edit;
    }

    @Override
    public TraversalControl visitNode(Node node, TraverserContext<Node> context) {
        edit.accept(node, context);
        return TraversalControl.CONTINUE;
    }
}

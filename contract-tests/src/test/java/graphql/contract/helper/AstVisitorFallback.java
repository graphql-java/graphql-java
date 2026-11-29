package graphql.contract.helper;

import graphql.Internal;
import graphql.language.Definition;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.language.Selection;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.Value;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

@Internal
public final class AstVisitorFallback extends NodeVisitorStub {
    private final String target;
    private String invocation;
    private Node<?> visited;
    private TraverserContext<Node> visitedContext;
    private int invocations;

    public AstVisitorFallback(String target) {
        this.target = target;
    }

    public TraversalControl visit(Node<?> node, TraverserContext<Node> context, String entryPoint) {
        return switch (entryPoint) {
            case "Value" -> super.visitValue((Value<?>) node, context);
            case "Definition" -> super.visitDefinition((Definition<?>) node, context);
            case "TypeDefinition" -> super.visitTypeDefinition((TypeDefinition<?>) node, context);
            case "Selection" -> super.visitSelection((Selection<?>) node, context);
            case "Type" -> super.visitType((Type<?>) node, context);
            default -> node.accept(context, this);
        };
    }

    @Override
    public TraversalControl visitValue(Value<?> node, TraverserContext<Node> context) {
        return target.equals("value") ? record("value", node, context) : super.visitValue(node, context);
    }

    @Override
    public TraversalControl visitDefinition(Definition<?> node, TraverserContext<Node> context) {
        return target.equals("definition") ? record("definition", node, context) : super.visitDefinition(node, context);
    }

    @Override
    public TraversalControl visitTypeDefinition(TypeDefinition<?> node, TraverserContext<Node> context) {
        return target.equals("type definition") ? record("type definition", node, context) : super.visitTypeDefinition(node, context);
    }

    @Override
    public TraversalControl visitSelection(Selection<?> node, TraverserContext<Node> context) {
        return target.equals("selection") ? record("selection", node, context) : super.visitSelection(node, context);
    }

    @Override
    public TraversalControl visitType(Type<?> node, TraverserContext<Node> context) {
        return target.equals("type") ? record("type", node, context) : super.visitType(node, context);
    }

    @Override
    public TraversalControl visitNode(Node node, TraverserContext<Node> context) {
        return record("node", node, context);
    }

    private TraversalControl record(String invocation, Node<?> node, TraverserContext<Node> context) {
        this.invocation = invocation;
        this.visited = node;
        this.visitedContext = context;
        invocations++;
        return TraversalControl.QUIT;
    }

    public String getInvocation() {
        return invocation;
    }

    public Node<?> getVisited() {
        return visited;
    }

    public TraverserContext<Node> getVisitedContext() {
        return visitedContext;
    }

    public int getInvocations() {
        return invocations;
    }
}

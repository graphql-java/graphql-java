package graphql.contract.helper;

import graphql.Internal;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import static graphql.util.TreeTransformerUtil.changeNode;

@Internal
public final class RetainConditionalSelections extends NodeVisitorStub {

    @Override
    @SuppressWarnings("rawtypes")
    public TraversalControl visitDirective(Directive directive, TraverserContext<Node> context) {
        String name = directive.getName();
        if (!name.equals("skip") && !name.equals("include")) {
            return TraversalControl.CONTINUE;
        }
        BooleanValue retain = BooleanValue.newBooleanValue(name.equals("include")).build();
        return changeNode(context, directive.transform(builder -> builder.arguments(directive.getArguments().stream()
                .map(argument -> argument.transform(replacement -> replacement.value(retain))).toList())));
    }
}

package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import static graphql.util.TreeTransformerUtil.changeNode;

@Internal
public final class ChangeAppliedDirectiveArgument extends GraphQLTypeVisitorStub {
    @Override
    public TraversalControl visitGraphQLAppliedDirectiveArgument(GraphQLAppliedDirectiveArgument argument,
                                                                  TraverserContext<GraphQLSchemaElement> context) {
        return changeNode(context, argument.transform(builder -> builder.valueProgrammatic("changed")));
    }
}

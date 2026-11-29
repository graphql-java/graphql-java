package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import static graphql.Scalars.GraphQLString;
import static graphql.util.TreeTransformerUtil.changeNode;

@Internal
public final class AddStringArgumentToFields extends GraphQLTypeVisitorStub {
    @Override
    public TraversalControl visitGraphQLFieldDefinition(GraphQLFieldDefinition node, TraverserContext<GraphQLSchemaElement> context) {
        changeNode(context, node.transform(field -> field.argument(argument -> argument.name("arg").type(GraphQLString))));
        return super.visitGraphQLFieldDefinition(node, context);
    }
}

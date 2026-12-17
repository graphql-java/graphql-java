package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import static graphql.util.TreeTransformerUtil.changeNode;
import static graphql.util.TreeTransformerUtil.deleteNode;

@Internal
public final class DuplicateSchemaTypeVisitor extends GraphQLTypeVisitorStub {
    private final GraphQLObjectType replacement;

    public DuplicateSchemaTypeVisitor(GraphQLObjectType replacement) {
        this.replacement = replacement;
    }

    @Override
    public TraversalControl visitGraphQLFieldDefinition(GraphQLFieldDefinition field, TraverserContext<GraphQLSchemaElement> context) {
        return field.getName().equals("fooDirect") ? deleteNode(context) : TraversalControl.CONTINUE;
    }

    @Override
    public TraversalControl visitGraphQLObjectType(GraphQLObjectType type, TraverserContext<GraphQLSchemaElement> context) {
        return type.getName().equals("TargetType") ? changeNode(context, replacement) : TraversalControl.CONTINUE;
    }
}

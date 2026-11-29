package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class SchemaBackReferenceRecorder extends GraphQLTypeVisitorStub {
    private final List<String> visits = new ArrayList<>();

    public List<String> visits() {
        return List.copyOf(visits);
    }

    @Override
    public TraversalControl visitGraphQLArgument(GraphQLArgument node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("argument: " + node.getName());
        return super.visitGraphQLArgument(node, context);
    }

    @Override
    public TraversalControl visitGraphQLTypeReference(GraphQLTypeReference node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("reference: " + node.getName());
        return super.visitGraphQLTypeReference(node, context);
    }

    @Override
    public TraversalControl visitGraphQLType(GraphQLSchemaElement node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("fallback: " + ((GraphQLNamedSchemaElement) node).getName());
        return TraversalControl.CONTINUE;
    }

    @Override
    public TraversalControl visitBackRef(TraverserContext<GraphQLSchemaElement> context) {
        visits.add("backRef: " + ((GraphQLNamedSchemaElement) context.thisNode()).getName());
        return TraversalControl.CONTINUE;
    }
}

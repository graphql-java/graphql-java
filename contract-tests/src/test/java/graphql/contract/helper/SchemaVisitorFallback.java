package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import org.jspecify.annotations.Nullable;

@Internal
public final class SchemaVisitorFallback extends GraphQLTypeVisitorStub {
    private @Nullable GraphQLSchemaElement element;
    private @Nullable TraverserContext<GraphQLSchemaElement> context;

    @Override
    public TraversalControl visitGraphQLType(GraphQLSchemaElement node, TraverserContext<GraphQLSchemaElement> context) {
        this.element = node;
        this.context = context;
        return TraversalControl.QUIT;
    }

    public @Nullable GraphQLSchemaElement getElement() {
        return element;
    }

    public @Nullable TraverserContext<GraphQLSchemaElement> getContext() {
        return context;
    }
}

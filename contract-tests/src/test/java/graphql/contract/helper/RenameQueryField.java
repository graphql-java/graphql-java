package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import static graphql.schema.FieldCoordinates.coordinates;

@Internal
public final class RenameQueryField extends GraphQLTypeVisitorStub {
    private final DataFetcher<String> fetcher;

    public RenameQueryField(DataFetcher<String> fetcher) {
        this.fetcher = fetcher;
    }

    @Override
    public TraversalControl visitGraphQLFieldDefinition(GraphQLFieldDefinition field, TraverserContext<GraphQLSchemaElement> context) {
        if (!field.getName().equals("foo")) {
            return TraversalControl.CONTINUE;
        }
        if (fetcher != null) {
            context.getVarFromParents(GraphQLCodeRegistry.Builder.class).dataFetcher(coordinates("Query", "fooChanged"), fetcher);
        }
        return changeNode(context, field.transform(builder -> builder.name("fooChanged")));
    }
}

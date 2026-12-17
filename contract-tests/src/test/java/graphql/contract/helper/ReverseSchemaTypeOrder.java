package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphqlTypeComparatorEnvironment;
import graphql.schema.GraphqlTypeComparatorRegistry;
import graphql.schema.GraphqlTypeComparators;

import java.util.Comparator;

@Internal
public final class ReverseSchemaTypeOrder implements GraphqlTypeComparatorRegistry {
    @Override
    public <T extends GraphQLSchemaElement> Comparator<? super T> getComparator(GraphqlTypeComparatorEnvironment environment) {
        return GraphqlTypeComparators.byNameAsc().reversed();
    }
}

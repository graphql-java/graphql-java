package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DelegatingDataFetchingEnvironment;

@Internal
public final class ContextOverridingFetchingEnvironment extends DelegatingDataFetchingEnvironment {
    private final GraphQLContext replacement;

    public ContextOverridingFetchingEnvironment(DataFetchingEnvironment delegate, GraphQLContext replacement) {
        super(delegate);
        this.replacement = replacement;
    }

    @Override
    public GraphQLContext getGraphQlContext() {
        return replacement;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getContext() {
        return (T) replacement.get("key");
    }
}

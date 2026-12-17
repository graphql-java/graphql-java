package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.LightDataFetcher;

import java.util.function.Supplier;

@Internal
public final class FixtureLightDataFetcher<T> implements LightDataFetcher<T> {

    private final DataFetcher<T> delegate;

    public FixtureLightDataFetcher(DataFetcher<T> delegate) {
        this.delegate = delegate;
    }

    @Override
    public T get(GraphQLFieldDefinition fieldDefinition, Object source, Supplier<DataFetchingEnvironment> environment)
            throws Exception {
        return delegate.get(environment.get());
    }

    @Override
    public T get(DataFetchingEnvironment environment) throws Exception {
        return delegate.get(environment);
    }
}

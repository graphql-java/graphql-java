package graphql.schema;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A {@link DataFetcherFactory} that is known to return the same {@link DataFetcher} for every field, every time.  Since
 * asking it has no effects and always gives the same answer, the engine may ask once and keep the data fetcher.
 *
 * @param <T> the type of the data fetcher
 */
@Internal
@NullMarked
public final class ConstantDataFetcherFactory<T extends @Nullable Object> implements DataFetcherFactory<T> {

    private final DataFetcher<T> dataFetcher;

    public ConstantDataFetcherFactory(DataFetcher<T> dataFetcher) {
        this.dataFetcher = dataFetcher;
    }

    public DataFetcher<T> getDataFetcher() {
        return dataFetcher;
    }

    @SuppressWarnings("deprecation")
    @Override
    public DataFetcher<T> get(DataFetcherFactoryEnvironment environment) {
        return dataFetcher;
    }

    @Override
    public DataFetcher<T> get(GraphQLFieldDefinition fieldDefinition) {
        return dataFetcher;
    }
}

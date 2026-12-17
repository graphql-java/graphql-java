package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.PropertyDataFetcherHelper;

@Internal
public final class PublicLambdaLookup implements AutoCloseable {
    private final boolean accessible;
    private final boolean lambdaFactory;

    public PublicLambdaLookup() {
        accessible = PropertyDataFetcher.setUseSetAccessible(false);
        lambdaFactory = PropertyDataFetcherHelper.setUseLambdaFactory(true);
        PropertyDataFetcher.clearReflectionCache();
    }

    @Override
    public void close() {
        PropertyDataFetcherHelper.setUseLambdaFactory(lambdaFactory);
        PropertyDataFetcher.setUseSetAccessible(accessible);
        PropertyDataFetcher.clearReflectionCache();
    }
}

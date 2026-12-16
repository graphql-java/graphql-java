package graphql.schema;

import graphql.Internal;
import graphql.VisibleForTesting;

import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * This class is the guts of a property data fetcher and also used in AST code to turn
 * in memory java objects into AST elements
 */
@Internal
public class PropertyDataFetcherHelper {

    private static final PropertyFetchingImpl impl = new PropertyFetchingImpl(DataFetchingEnvironment.class);
    private static final Supplier<Object> ALWAYS_NULL = () -> null;

    public static Object getPropertyValue(String propertyName, Object object, GraphQLType graphQLType) {
        return impl.getPropertyValue(propertyName, object, graphQLType, false, ALWAYS_NULL);
    }

    public static Object getPropertyValue(String propertyName, Object object, GraphQLType graphQLType, Supplier<DataFetchingEnvironment> environment) {
        return impl.getPropertyValue(propertyName, object, graphQLType, true, environment);
    }

    /**
     * Makes a {@link PropertyReader} for a data fetcher that does nothing but read a property from the source object
     *
     * @param dataFetcher     the data fetcher of the field
     * @param fieldDefinition the field being fetched
     *
     * @return a new reader that returns what the data fetcher would return, or null if the data fetcher does something else
     */
    public static @Nullable PropertyReader newPropertyReader(DataFetcher<?> dataFetcher, GraphQLFieldDefinition fieldDefinition) {
        String propertyName = null;
        // these exact classes only - a derived class can do anything
        if (dataFetcher == SingletonPropertyDataFetcher.singleton()) {
            propertyName = fieldDefinition.getName();
        } else if (dataFetcher.getClass() == PropertyDataFetcher.class) {
            propertyName = ((PropertyDataFetcher<?>) dataFetcher).getPropertyName();
        }
        return propertyName == null ? null : new PropertyReader(impl, propertyName, fieldDefinition.getType());
    }

    public static void clearReflectionCache() {
        impl.clearReflectionCache();
    }

    public static boolean setUseSetAccessible(boolean flag) {
        return impl.setUseSetAccessible(flag);
    }

    @VisibleForTesting
    public static boolean setUseLambdaFactory(boolean flag) {
        return impl.setUseLambdaFactory(flag);
    }

    public static boolean setUseNegativeCache(boolean flag) {
        return impl.setUseNegativeCache(flag);
    }
}

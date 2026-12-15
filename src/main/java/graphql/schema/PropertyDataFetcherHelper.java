package graphql.schema;

import graphql.Internal;
import graphql.VisibleForTesting;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;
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

    private static volatile Object generation = new Object();

    public static Object cacheGeneration() {
        return generation;
    }

    public static @Nullable Function<Object, @Nullable Object> cachedGetter(String propertyName, Object source) {
        return impl.cachedGetter(propertyName, source);
    }

    public static void clearReflectionCache() {
        impl.clearReflectionCache();
        generation = new Object();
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

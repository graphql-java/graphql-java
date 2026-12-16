package graphql.schema;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Reads one property from many objects, giving the same values as {@link PropertyDataFetcher}, but remembers how the property of the first
 * few classes it sees is accessed.  Since the source objects of a field are nearly always of very few classes, most reads need a class comparison or two
 * instead of two map lookups.  Objects of other classes take those lookups.
 * <p>
 * The engine keeps one of these next to each field.  It can be used by many threads and it can be kept for as long as you like, but it
 * holds onto the classes it remembers.
 *
 * @see PropertyDataFetcherHelper#newPropertyReader(DataFetcher, GraphQLFieldDefinition)
 */
@Internal
@NullMarked
public final class PropertyReader {

    private static final int MAX_KNOWN_CLASSES = 4;

    private final PropertyFetchingImpl impl;
    private final String propertyName;
    private final GraphQLType graphQLType;

    // A data race on this field is harmless: it is immutable, and any value it ever had is either usable or is recognised as not usable
    private @Nullable KnownAccess knownAccess;

    PropertyReader(PropertyFetchingImpl impl, String propertyName, GraphQLType graphQLType) {
        this.impl = impl;
        this.propertyName = propertyName;
        this.graphQLType = graphQLType;
    }

    /**
     * Reads the property from the object
     *
     * @param object      the source object, which may be null
     * @param environment supplies the environment for getters that take one, and is otherwise not called
     *
     * @return the value of the property, or null if there is no object or no such property
     */
    public @Nullable Object read(@Nullable Object object, Supplier<DataFetchingEnvironment> environment) {
        if (object == null) {
            return null;
        }
        KnownAccess known = this.knownAccess;
        if (known != null && known.cacheIdentity != impl.getCacheIdentity()) {
            known = null;
        }
        for (KnownAccess access = known; access != null; access = access.next) {
            if (access.objectClass == object.getClass()) {
                return impl.getPropertyValue(access.accessor, propertyName, object, environment);
            }
        }
        Object value = impl.getPropertyValue(propertyName, object, graphQLType, true, environment);
        if (!(object instanceof Map) && (known == null || known.count < MAX_KNOWN_CLASSES)) {
            rememberAccess(object.getClass(), known);
        }
        return value;
    }

    private void rememberAccess(Class<?> objectClass, @Nullable KnownAccess next) {
        // the identity is read first: if the accessor is removed or replaced in between then we remember something that is never used
        Object cacheIdentity = impl.getCacheIdentity();
        Object accessor = impl.getKnownAccessor(objectClass, propertyName);
        if (accessor != null) {
            // everything in the chain has to be of the same identity
            KnownAccess usable = next != null && next.cacheIdentity == cacheIdentity ? next : null;
            this.knownAccess = new KnownAccess(cacheIdentity, objectClass, accessor, usable);
        }
    }

    /**
     * @return the name of the property, which is also the key when the source object is a map
     */
    public String getPropertyName() {
        return propertyName;
    }

    private static final class KnownAccess {
        final Object cacheIdentity;
        final Class<?> objectClass;
        final Object accessor;
        final @Nullable KnownAccess next;
        final int count;

        KnownAccess(Object cacheIdentity, Class<?> objectClass, Object accessor, @Nullable KnownAccess next) {
            this.cacheIdentity = cacheIdentity;
            this.objectClass = objectClass;
            this.accessor = accessor;
            this.next = next;
            this.count = next == null ? 1 : next.count + 1;
        }
    }
}

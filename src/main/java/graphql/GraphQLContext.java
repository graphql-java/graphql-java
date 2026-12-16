package graphql;

import graphql.execution.ResultNodesInfo;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static graphql.Assert.assertNotNull;


/**
 * This context object can be used to contain key values that can be useful as "context" when executing
 * {@link graphql.schema.DataFetcher}s
 *
 * <pre>
 * {@code
 *     DataFetcher df = new DataFetcher() {
 *        public Object get(DataFetchingEnvironment env) {
 *            GraphQLContext ctx = env.getGraphqlContext()
 *            User currentUser = ctx.getOrDefault("userKey",new AnonymousUser())
 *            ...
 *        }
 *     }
 * }
 * </pre>
 *
 * You can set this up via {@link ExecutionInput#getGraphQLContext()}
 *
 * All keys and values in the context MUST be non null.
 * <p>
 * The class is mutable via a thread safe implementation but it is recommended to try to use this class in an immutable way if you can.
 */
@PublicApi
@ThreadSafe
@SuppressWarnings("unchecked")
@NullMarked
public class GraphQLContext {

    private final ContextEntries entries;

    private GraphQLContext(ContextEntries entries) {
        this.entries = entries;
    }

    /**
     * Deletes a key in the context
     *
     * @param key the key to delete
     *
     * @return this GraphQLContext object
     */
    public GraphQLContext delete(Object key) {
        entries.map().remove(assertNotNull(key));
        return this;
    }

    /**
     * Returns a value in the context by key
     *
     * @param key the key to look up
     * @param <T> for two
     *
     * @return a value or null
     */
    public <T> @Nullable T get(Object key) {
        return (T) entries.get(assertNotNull(key));
    }

    /**
     * Returns a value in the context by key
     *
     * @param key          the key to look up
     * @param defaultValue the default value to use if these is no key entry
     * @param <T>          for two
     *
     * @return a value or default value
     */
    public <T> T getOrDefault(Object key, T defaultValue) {
        T value = (T) entries.get(assertNotNull(key));
        return value != null ? value : defaultValue;
    }

    /**
     * Returns a {@link Optional} value in the context by key
     *
     * @param key the key to look up
     * @param <T> for two
     *
     * @return a value or an empty optional value
     */
    public <T> Optional<T> getOrEmpty(Object key) {
        T t = (T) entries.get(assertNotNull(key));
        return Optional.ofNullable(t);
    }

    /**
     * This returns true if the value at the specified key is equal to
     * {@link Boolean#TRUE}
     *
     * @param key the key to look up
     *
     * @return true if the value is equal to {@link Boolean#TRUE}
     */
    public boolean getBoolean(Object key) {
        Object val = entries.get(assertNotNull(key));
        return Boolean.TRUE.equals(val);
    }

    /**
     * This returns true if the value at the specified key is equal to
     * {@link Boolean#TRUE} or the default value if the key is missing
     *
     * @param key          the key to look up
     * @param defaultValue the value to use if the key is not present
     *
     * @return true if the value is equal to {@link Boolean#TRUE}
     */
    public boolean getBoolean(Object key, Boolean defaultValue) {
        Object val = getOrDefault(key, defaultValue);
        return Boolean.TRUE.equals(val);
    }

    /**
     * Returns true if the context contains a value for that key
     *
     * @param key the key to lookup
     *
     * @return true if there is a value for that key
     */
    public boolean hasKey(Object key) {
        return entries.get(assertNotNull(key)) != null;
    }

    /**
     * Puts a value into the context
     *
     * @param key   the key to set
     * @param value the new value (which not must be null)
     *
     * @return this {@link GraphQLContext} object
     */
    public GraphQLContext put(Object key, Object value) {
        entries.put(assertNotNull(key), assertNotNull(value));
        return this;
    }

    /**
     * Puts all of the values into the context
     *
     * @param map the map of values to use
     *
     * @return this {@link GraphQLContext} object
     */
    public GraphQLContext putAll(Map<?, Object> map) {
        assertNotNull(map);
        for (Map.Entry<?, Object> entry : map.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
        return this;
    }

    /**
     * Puts all of the values into the context
     *
     * @param context the other context to use
     *
     * @return this {@link GraphQLContext} object
     */
    public GraphQLContext putAll(GraphQLContext context) {
        assertNotNull(context);
        return putAll(context.entries.map());
    }

    /**
     * Puts all of the values into the context
     *
     * @param contextBuilder the other context to use
     *
     * @return this {@link GraphQLContext} object
     */
    public GraphQLContext putAll(GraphQLContext.Builder contextBuilder) {
        assertNotNull(contextBuilder);
        return putAll(contextBuilder.build());
    }

    /**
     * Puts all of the values into the context
     *
     * @param contextBuilderConsumer a call back to that gives out a builder to use
     *
     * @return this {@link GraphQLContext} object
     */
    public GraphQLContext putAll(Consumer<GraphQLContext.Builder> contextBuilderConsumer) {
        assertNotNull(contextBuilderConsumer);
        Builder builder = newContext();
        contextBuilderConsumer.accept(builder);
        return putAll(builder);
    }

    /**
     * Attempts to compute a mapping for the specified key and its
     * current mapped value (or null if there is no current mapping).
     *
     * @param key               key with which the specified value is to be associated
     * @param remappingFunction the function to compute a value
     * @param <T>               for two
     *
     * @return the new value associated with the specified key, or null if none
     */
    public <T> @Nullable T compute(Object key, BiFunction<Object, ? super T, ? extends T> remappingFunction) {
        assertNotNull(remappingFunction);
        entries.beforeAdding(assertNotNull(key));
        return (T) entries.map().compute(key, (k, v) -> remappingFunction.apply(k, (T) v));
    }

    /**
     * If the specified key is not already associated with a value (or is mapped to null),
     * attempts to compute its value using the given mapping function and enters it into this map unless null.
     *
     * @param key             key with which the specified value is to be associated
     * @param mappingFunction the function to compute a value
     * @param <T>             for two
     *
     * @return the current (existing or computed) value associated with the specified key, or null if the computed value is null
     */

    public <T> @Nullable T computeIfAbsent(Object key, Function<Object, ? extends T> mappingFunction) {
        entries.beforeAdding(assertNotNull(key));
        return (T) entries.map().computeIfAbsent(key, assertNotNull(mappingFunction));
    }

    /**
     * If the value for the specified key is present and non-null,
     * attempts to compute a new mapping given the key and its current mapped value.
     *
     * @param key               key with which the specified value is to be associated
     * @param remappingFunction the function to compute a value
     * @param <T>               for two
     *
     * @return the new value associated with the specified key, or null if none
     */

    public <T> @Nullable T computeIfPresent(Object key, BiFunction<Object, ? super T, ? extends T> remappingFunction) {
        assertNotNull(remappingFunction);
        return (T) entries.map().computeIfPresent(assertNotNull(key), (k, v) -> remappingFunction.apply(k, (T) v));
    }

    /**
     * @return a stream of entries in the context
     */
    public Stream<Map.Entry<Object, Object>> stream() {
        return entries.map().entrySet().stream();
    }

    /**
     * @param engineKeys some of the constants in {@link EngineKeys}
     *
     * @return false if none of these settings has ever been in this context, so there is no need to look for them
     */
    @Internal
    public boolean mayHave(int engineKeys) {
        return entries.mayHave(engineKeys);
    }

    /**
     * Puts the information about a request under {@link ResultNodesInfo#RESULT_NODES_INFO}.
     *
     * @param nodesInfo the information
     */
    @Internal
    public void putResultNodesInfo(ResultNodesInfo nodesInfo) {
        entries.putNodesInfo(nodesInfo);
    }

    /**
     * Makes sure that there is something under {@link graphql.extensions.ExtensionsBuilder}, by default a builder without any changes.
     */
    @Internal
    public void addExtensionsBuilderIfAbsent() {
        entries.addExtensionsBuilderIfAbsent();
    }

    /**
     * @return true if there is only the default extensions builder and nobody has it yet, so there are no changes in it
     */
    @Internal
    public boolean hasUnusedExtensionsBuilder() {
        return entries.hasUnseenExtensionsBuilder();
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        GraphQLContext that = (GraphQLContext) o;
        return entries.map().equals(that.entries.map());
    }

    @Override
    public int hashCode() {
        return Objects.hash(entries.map());
    }

    @Override
    public String toString() {
        return entries.map().toString();
    }

    /**
     * Creates a new GraphqlContext with the map of context added to it
     *
     * @param mapOfContext the map of context value to use
     *
     * @return the new GraphqlContext
     */
    public static GraphQLContext of(Map<?, Object> mapOfContext) {
        return new Builder().of(mapOfContext).build();
    }

    /**
     * Creates a new GraphqlContext with the map of context added to it
     *
     * @param contextBuilderConsumer a callback that is given a new builder
     *
     * @return the new GraphqlContext
     */
    public static GraphQLContext of(Consumer<GraphQLContext.Builder> contextBuilderConsumer) {
        Builder builder = GraphQLContext.newContext();
        contextBuilderConsumer.accept(builder);
        return of(builder.entries.map());
    }

    /**
     * @return a new and empty graphql context object
     */
    public static GraphQLContext getDefault() {
        return GraphQLContext.newContext().build();
    }

    /**
     * Creates a new GraphqlContext builder
     *
     * @return the new builder
     */
    public static Builder newContext() {
        return new Builder();
    }

    @NullUnmarked
    public static class Builder {
        private final ContextEntries entries = new ContextEntries();

        public Builder put(
                Object key1, Object value1
        ) {
            return putImpl(
                    key1, value1
            );
        }

        public Object get(Object key) {
            return entries.get(Objects.requireNonNull(key));
        }

        public boolean getBoolean(Object key) {
            return Boolean.parseBoolean(String.valueOf(get(key)));
        }


        public Builder of(
                Object key1, Object value1
        ) {
            return putImpl(
                    key1, value1
            );
        }

        public Builder of(
                Object key1, Object value1,
                Object key2, Object value2
        ) {
            return putImpl(
                    key1, value1,
                    key2, value2
            );
        }

        public Builder of(
                Object key1, Object value1,
                Object key2, Object value2,
                Object key3, Object value3
        ) {
            return putImpl(
                    key1, value1,
                    key2, value2,
                    key3, value3
            );
        }

        public Builder of(
                Object key1, Object value1,
                Object key2, Object value2,
                Object key3, Object value3,
                Object key4, Object value4
        ) {
            return putImpl(
                    key1, value1,
                    key2, value2,
                    key3, value3,
                    key4, value4
            );
        }

        public Builder of(
                Object key1, Object value1,
                Object key2, Object value2,
                Object key3, Object value3,
                Object key4, Object value4,
                Object key5, Object value5
        ) {
            return putImpl(
                    key1, value1,
                    key2, value2,
                    key3, value3,
                    key4, value4,
                    key5, value5
            );
        }

        /**
         * Adds all of the values in the map into the context builder.  All keys and values MUST be non null
         *
         * @param mapOfContext the map to put into context
         *
         * @return this builder
         */
        public Builder of(Map<?, Object> mapOfContext) {
            assertNotNull(mapOfContext);
            for (Map.Entry<?, Object> entry : mapOfContext.entrySet()) {
                entries.put(assertNotNull(entry.getKey()), assertNotNull(entry.getValue()));
            }
            return this;
        }

        /**
         * Adds all of the values in the map into the context builder.  All keys and values MUST be non null
         *
         * @param mapOfContext the map to put into context
         *
         * @return this builder
         */
        public Builder putAll(Map<?, Object> mapOfContext) {
            return of(mapOfContext);
        }

        /**
         * Adds all of the values in the map into the context builder.  All keys and values MUST be non null
         *
         * @param graphQLContext a previous graphql context
         *
         * @return this builder
         */
        public Builder of(GraphQLContext graphQLContext) {
            assertNotNull(graphQLContext);
            return of(graphQLContext.entries.map());
        }

        /**
         * Adds all of the values in the map into the context builder.  All keys and values MUST be non null
         *
         * @param graphQLContextBuilder a graphql context builder
         *
         * @return this builder
         */
        public Builder of(GraphQLContext.Builder graphQLContextBuilder) {
            assertNotNull(graphQLContextBuilder);
            return of(graphQLContextBuilder.build());
        }

        private Builder putImpl(Object... kvs) {
            for (int i = 0; i < kvs.length; i = i + 2) {
                Object k = kvs[i];
                Object v = kvs[i + 1];
                entries.put(assertNotNull(k), assertNotNull(v));
            }
            return this;
        }

        public GraphQLContext build() {
            return new GraphQLContext(entries);
        }
    }
}

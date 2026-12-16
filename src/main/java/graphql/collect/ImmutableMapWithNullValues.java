package graphql.collect;

import graphql.Assert;
import graphql.Internal;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The standard ImmutableMap does not allow null values. The implementation does.
 * We have cases in graphql, around arguments where a map entry can be explicitly set to null
 * and we want immutable smart maps for these cases.
 *
 * @param <K> for key
 * @param <V> for victory
 */
@SuppressWarnings({"NullableProblems", "unchecked", "rawtypes"})
@Internal
public final class ImmutableMapWithNullValues<K, V> implements Map<K, V> {

    // not necessarily unmodifiable, so every view of it has to be wrapped
    private final Map<K, V> delegate;

    private static final ImmutableMapWithNullValues emptyMap = new ImmutableMapWithNullValues(new ArrayMap<>(new Object[0], 0));

    private ImmutableMapWithNullValues(Map<K, V> delegate) {
        this.delegate = delegate;
    }

    public static <K, V> ImmutableMapWithNullValues<K, V> emptyMap() {
        return emptyMap;
    }

    public static <K, V> ImmutableMapWithNullValues<K, V> copyOf(Map<K, V> map) {
        Assert.assertNotNull(map);
        if (map instanceof ImmutableMapWithNullValues) {
            return (ImmutableMapWithNullValues<K, V>) map;
        }
        if (map.isEmpty()) {
            return emptyMap();
        }
        if (map.size() > ArrayMap.MAX_SIZE) {
            return new ImmutableMapWithNullValues<>(new LinkedHashMap<>(map));
        }
        Builder<K, V> builder = builderWithExpectedSize(map.size());
        for (Entry<K, V> entry : map.entrySet()) {
            builder.put(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    public static <K, V> Builder<K, V> builderWithExpectedSize(int expectedSize) {
        return new Builder<>(expectedSize);
    }

    @Override
    public int size() {
        return delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    @Override
    public boolean containsKey(Object key) {
        return delegate.containsKey(key);
    }

    @Override
    public boolean containsValue(Object value) {
        return delegate.containsValue(value);
    }

    @Override
    public V get(Object key) {
        return delegate.get(key);
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V put(K key, V value) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V remove(Object key) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public void putAll(Map<? extends K, ? extends V> m) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public void clear() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Set<K> keySet() {
        return Collections.unmodifiableSet(delegate.keySet());
    }

    @Override
    public Collection<V> values() {
        return Collections.unmodifiableCollection(delegate.values());
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return Collections.unmodifiableMap(delegate).entrySet();
    }

    @Override
    public boolean equals(Object o) {
        return o == this || delegate.equals(o);
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public V getOrDefault(Object key, V defaultValue) {
        return delegate.getOrDefault(key, defaultValue);
    }

    @Override
    public void forEach(BiConsumer<? super K, ? super V> action) {
        delegate.forEach(action);
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> function) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V putIfAbsent(K key, V value) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public boolean remove(Object key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public boolean replace(K key, V oldValue, V newValue) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V replace(K key, V value) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated(since = "2020-11-10")
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> remappingFunction) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String toString() {
        return delegate.toString();
    }

    /**
     * Collects entries like a {@link LinkedHashMap}, without needing one while there are only a few.
     */
    public static final class Builder<K, V> {
        private Object[] keysAndValues;
        private int length;
        private Map<K, V> large;

        private Builder(int expectedSize) {
            this.keysAndValues = new Object[2 * Math.min(expectedSize, ArrayMap.MAX_SIZE)];
        }

        public void put(K key, V value) {
            if (large != null) {
                large.put(key, value);
                return;
            }
            int index = ArrayMap.indexOf(keysAndValues, length, key);
            if (index >= 0) {
                keysAndValues[index + 1] = value;
                return;
            }
            if (length == 2 * ArrayMap.MAX_SIZE) {
                large = new LinkedHashMap<>(new ArrayMap<>(keysAndValues, length));
                large.put(key, value);
                return;
            }
            if (length == keysAndValues.length) {
                keysAndValues = Arrays.copyOf(keysAndValues, Math.min(length + 4, 2 * ArrayMap.MAX_SIZE));
            }
            keysAndValues[length] = key;
            keysAndValues[length + 1] = value;
            length += 2;
        }

        /**
         * The builder must not be used again.
         */
        public ImmutableMapWithNullValues<K, V> build() {
            if (large != null) {
                return new ImmutableMapWithNullValues<>(large);
            }
            return length == 0 ? emptyMap() : new ImmutableMapWithNullValues<>(new ArrayMap<>(keysAndValues, length));
        }
    }
}

package graphql.collect;

import graphql.Internal;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * An unmodifiable, insertion ordered map for a handful of entries. Keys and values alternate in one array, which takes a
 * quarter of the memory of a {@link java.util.LinkedHashMap} and is as fast to search while it is small.
 */
@Internal
final class ArrayMap<K, V> extends AbstractMap<K, V> {

    static final int MAX_SIZE = 8;

    private final Object[] keysAndValues;
    private final int length;

    /**
     * @param keysAndValues alternating distinct keys and their values, owned by this map from now on
     * @param length        the number of array elements in use
     */
    ArrayMap(Object[] keysAndValues, int length) {
        this.keysAndValues = keysAndValues;
        this.length = length;
    }

    static int indexOf(Object[] keysAndValues, int length, Object key) {
        // keys can be very long and differ only at the end, but strings know their hash code
        int hash = Objects.hashCode(key);
        for (int i = 0; i < length; i += 2) {
            Object candidate = keysAndValues[i];
            if (candidate == key || (key != null && candidate != null && candidate.hashCode() == hash && key.equals(candidate))) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int size() {
        return length >> 1;
    }

    @Override
    public boolean containsKey(Object key) {
        return indexOf(keysAndValues, length, key) >= 0;
    }

    @Override
    @SuppressWarnings("unchecked")
    public V get(Object key) {
        int index = indexOf(keysAndValues, length, key);
        return index < 0 ? null : (V) keysAndValues[index + 1];
    }

    @Override
    @SuppressWarnings("unchecked")
    public void forEach(BiConsumer<? super K, ? super V> action) {
        Objects.requireNonNull(action);
        for (int i = 0; i < length; i += 2) {
            action.accept((K) keysAndValues[i], (V) keysAndValues[i + 1]);
        }
    }

    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Map.Entry<K, V>> iterator() {
                return entryIterator();
            }

            @Override
            public int size() {
                return ArrayMap.this.size();
            }
        };
    }

    private Iterator<Map.Entry<K, V>> entryIterator() {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                return next < length;
            }

            @Override
            @SuppressWarnings("unchecked")
            public Map.Entry<K, V> next() {
                if (next >= length) {
                    throw new NoSuchElementException();
                }
                Map.Entry<K, V> entry = new SimpleImmutableEntry<>((K) keysAndValues[next], (V) keysAndValues[next + 1]);
                next += 2;
                return entry;
            }
        };
    }
}

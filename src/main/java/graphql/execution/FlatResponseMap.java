package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.Serializable;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static graphql.Assert.assertNotNull;

/** Owns the value array. Only the immutable ordered keys are shared between results. */
@Internal
@NullMarked
public final class FlatResponseMap extends AbstractMap<String, @Nullable Object> implements Serializable {
    private final List<String> keys;
    private @Nullable Object[] values;
    private @Nullable Map<String, @Nullable Object> expanded;

    public FlatResponseMap(List<String> keys, @Nullable Object[] values) {
        this.keys = keys;
        this.values = values;
    }

    @Override
    public int size() {
        return expanded == null ? keys.size() : expanded.size();
    }

    @Override
    public boolean containsKey(@Nullable Object key) {
        return expanded == null ? key != null && keys.contains(key) : expanded.containsKey(key);
    }

    @Override
    public @Nullable Object get(@Nullable Object key) {
        if (expanded != null) {
            return expanded.get(key);
        }
        int index = key == null ? -1 : keys.indexOf(key);
        return index < 0 ? null : values[index];
    }

    @Override
    public @Nullable Object put(@Nullable String key, @Nullable Object value) {
        if (expanded != null || key == null) {
            return expand().put(key, value);
        }
        int index = keys.indexOf(key);
        if (index < 0) {
            return expand().put(key, value);
        }
        Object previous = values[index];
        values[index] = value;
        return previous;
    }

    @Override
    public @Nullable Object remove(@Nullable Object key) {
        return expand().remove(key);
    }

    @Override
    public void clear() {
        expand().clear();
    }

    @Override
    public Set<Entry<String, @Nullable Object>> entrySet() {
        return new FlatResponseEntries(this);
    }

    public Iterator<Entry<String, @Nullable Object>> iterator() {
        return expanded == null ? new FlatResponseIterator(this, keys) : expanded.entrySet().iterator();
    }

    public @Nullable Object valueAt(int index) {
        return expanded == null ? values[index] : expanded.get(keys.get(index));
    }

    @Override
    public void forEach(BiConsumer<? super String, ? super @Nullable Object> action) {
        assertNotNull(action);
        if (expanded != null) {
            expanded.forEach(action);
            return;
        }
        for (int i = 0; i < keys.size(); i++) {
            action.accept(keys.get(i), valueAt(i));
        }
    }

    private Map<String, @Nullable Object> expand() {
        if (expanded == null) {
            expanded = ResponseMapFactory.DEFAULT.createInsertionOrdered(keys, Arrays.asList(values));
            values = new Object[0];
        }
        return expanded;
    }

    private Object writeReplace() {
        return expanded == null ? ResponseMapFactory.DEFAULT.createInsertionOrdered(keys, Arrays.asList(values)) : expanded;
    }
}

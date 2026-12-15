package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map.Entry;
import java.util.Objects;

@Internal
@NullMarked
public final class FlatResponseEntry implements Entry<String, @Nullable Object> {
    private final FlatResponseMap map;
    private final String key;
    private final int index;

    public FlatResponseEntry(FlatResponseMap map, String key, int index) {
        this.map = map;
        this.key = key;
        this.index = index;
    }

    @Override
    public String getKey() {
        return key;
    }

    @Override
    public @Nullable Object getValue() {
        return map.valueAt(index);
    }

    @Override
    public @Nullable Object setValue(@Nullable Object value) {
        return map.put(key, value);
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof Entry<?, ?> entry && key.equals(entry.getKey()) && Objects.equals(getValue(), entry.getValue());
    }

    @Override
    public int hashCode() {
        return key.hashCode() ^ Objects.hashCode(getValue());
    }

    @Override
    public String toString() {
        return key + "=" + getValue();
    }
}

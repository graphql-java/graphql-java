package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.List;
import java.util.Map.Entry;
import java.util.NoSuchElementException;

@Internal
@NullMarked
public final class FlatResponseIterator implements Iterator<Entry<String, @Nullable Object>> {
    private final FlatResponseMap map;
    private final List<String> keys;
    private int index;
    private boolean removable;

    public FlatResponseIterator(FlatResponseMap map, List<String> keys) {
        this.map = map;
        this.keys = keys;
    }

    @Override
    public boolean hasNext() {
        return index < keys.size();
    }

    @Override
    public Entry<String, @Nullable Object> next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        removable = true;
        return new FlatResponseEntry(map, keys.get(index), index++);
    }

    @Override
    public void remove() {
        if (!removable) {
            throw new IllegalStateException();
        }
        map.remove(keys.get(index - 1));
        removable = false;
    }
}

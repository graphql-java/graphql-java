package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map.Entry;

/** The view stays live when a structural mutation expands the map. */
@Internal
@NullMarked
public final class FlatResponseEntries extends AbstractSet<Entry<String, @Nullable Object>> {
    private final FlatResponseMap map;

    public FlatResponseEntries(FlatResponseMap map) {
        this.map = map;
    }

    @Override
    public int size() {
        return map.size();
    }

    @Override
    public Iterator<Entry<String, @Nullable Object>> iterator() {
        return map.iterator();
    }
}

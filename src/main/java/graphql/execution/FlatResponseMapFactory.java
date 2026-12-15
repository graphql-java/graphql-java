package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Opt in via GraphQL.unusualConfiguration(input).responseMapFactory().setFactory(INSTANCE).
 * The default response map remains a LinkedHashMap. Linear key lookup is bounded to small selections.
 */
@Internal
@NullMarked
public final class FlatResponseMapFactory implements ResponseMapFactory {
    public static final FlatResponseMapFactory INSTANCE = new FlatResponseMapFactory();
    public static final int MAX_FIELDS = 16;

    private FlatResponseMapFactory() {
    }

    @Override
    public Map<String, @Nullable Object> createInsertionOrdered(List<String> keys, List<@Nullable Object> values) {
        if (keys.size() > MAX_FIELDS) {
            return DEFAULT.createInsertionOrdered(keys, values);
        }
        return new FlatResponseMap(List.copyOf(keys), values.toArray());
    }
}

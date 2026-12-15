package graphql.execution;

import graphql.Internal;
import graphql.schema.PropertyDataFetcherHelper;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** A request-local snapshot of previously resolved no-argument property getters. */
@Internal
@NullMarked
public final class PlannedGetters {
    private final Class<?> sourceType;
    private final Object generation;
    private final List<@Nullable Function<Object, @Nullable Object>> getters;

    public PlannedGetters(PlannedSelectionSet selection, Object source) {
        sourceType = source.getClass();
        generation = PropertyDataFetcherHelper.cacheGeneration();
        getters = new ArrayList<>(selection.size());
        for (int i = 0; i < selection.size(); i++) {
            getters.add(PropertyDataFetcherHelper.cachedGetter(selection.getField(i).getField().getName(), source));
        }
    }

    public boolean matches(Object source) {
        return source.getClass() == sourceType;
    }

    public boolean isCurrent() {
        return generation == PropertyDataFetcherHelper.cacheGeneration();
    }

    public @Nullable Function<Object, @Nullable Object> get(int index) {
        return isCurrent() ? getters.get(index) : null;
    }

    public void bind(int index, PlannedField field, Object source) {
        getters.set(index, PropertyDataFetcherHelper.cachedGetter(field.getField().getName(), source));
    }
}

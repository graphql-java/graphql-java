package graphql.execution;

import com.google.common.collect.ImmutableList;
import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fields of one object, for the {@link ExecutionStrategyParameters} that instrumentations and custom strategies are given.
 * <p>
 * They can replace fields in the map, which must not be noticed by any other object.  So this starts out as a {@link SelectionPlan} and copies its map
 * as soon as somebody asks for it.
 */
@Internal
@NullMarked
final class OwnSelectionSet extends MergedSelectionSet {

    private final SelectionPlan plan;
    private volatile @Nullable Map<String, MergedField> ownFields;

    OwnSelectionSet(SelectionPlan plan) {
        this.plan = plan;
    }

    /**
     * @param fields the fields of an object
     *
     * @return the plan they come from, or null if there is none or if they may have been changed
     */
    static @Nullable SelectionPlan planOf(@Nullable MergedSelectionSet fields) {
        if (!(fields instanceof OwnSelectionSet)) {
            return null;
        }
        OwnSelectionSet own = (OwnSelectionSet) fields;
        return own.ownFields == null ? own.plan : null;
    }

    @Override
    public Map<String, MergedField> getSubFields() {
        Map<String, MergedField> fields = ownFields;
        return fields != null ? fields : copyFields();
    }

    private synchronized Map<String, MergedField> copyFields() {
        Map<String, MergedField> fields = ownFields;
        if (fields == null) {
            ownFields = fields = new LinkedHashMap<>(plan.getSubFields());
        }
        return fields;
    }

    private Map<String, MergedField> currentFields() {
        Map<String, MergedField> fields = ownFields;
        return fields != null ? fields : plan.getSubFields();
    }

    @Override
    public List<MergedField> getSubFieldsList() {
        return ImmutableList.copyOf(currentFields().values());
    }

    @Override
    public List<String> getKeys() {
        return plan.getKeys();
    }

    @Override
    public int size() {
        return currentFields().size();
    }

    @Override
    public Set<String> keySet() {
        return getSubFields().keySet();
    }

    @Override
    public @Nullable MergedField getSubField(String key) {
        return currentFields().get(key);
    }

    @Override
    public boolean isEmpty() {
        return currentFields().isEmpty();
    }
}

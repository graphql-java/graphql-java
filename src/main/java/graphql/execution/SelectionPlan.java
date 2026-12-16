package graphql.execution;

import graphql.Internal;
import graphql.introspection.Introspection;
import graphql.schema.GraphQLObjectType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fields selected on one object type at one place of an operation, collected once and shared by every object of that
 * type which appears there.
 * <p>
 * User code gets an {@link OwnSelectionSet} instead, because it may change what it is given.
 */
@Internal
@NullMarked
public class SelectionPlan extends MergedSelectionSet {

    private final ExecutionPlan executionPlan;
    private final GraphQLObjectType objectType;
    private final MergedField[] fields;
    private final boolean hasSchemaFields;
    // worked out when it is first needed, possibly by several threads with the same outcome
    private volatile PlannedField @Nullable [] plannedFields;
    private volatile boolean unknownFields;
    private volatile boolean onlyPlainLeaves;
    // a plan is kept for long and most are never asked for this
    private volatile @Nullable MergedSelectionSet fieldsByKey;

    SelectionPlan(ExecutionPlan executionPlan, GraphQLObjectType objectType, Map<String, MergedField> subFields) {
        this.executionPlan = executionPlan;
        this.objectType = objectType;
        this.fields = subFields.values().toArray(new MergedField[0]);
        boolean hasSchemaFields = false;
        for (MergedField field : fields) {
            hasSchemaFields |= field.getName().equals(Introspection.SchemaMetaFieldDef.getName()) || field.getName().equals(Introspection.TypeMetaFieldDef.getName());
            if (field.hasSubSelection()) {
                executionPlan.plansOf(field);
            }
        }
        this.hasSchemaFields = hasSchemaFields;
    }

    private MergedSelectionSet getFieldsByKey() {
        MergedSelectionSet fieldsByKey = this.fieldsByKey;
        if (fieldsByKey == null) {
            Map<String, MergedField> map = new LinkedHashMap<>();
            for (MergedField field : fields) {
                map.put(field.getResultKey(), field);
            }
            // shared, so nobody may change it
            this.fieldsByKey = fieldsByKey = new MergedSelectionSet(Collections.unmodifiableMap(map));
        }
        return fieldsByKey;
    }

    @Override
    public Map<String, MergedField> getSubFields() {
        return getFieldsByKey().getSubFields();
    }

    @Override
    public List<MergedField> getSubFieldsList() {
        return getFieldsByKey().getSubFieldsList();
    }

    @Override
    public int size() {
        return fields.length;
    }

    @Override
    public Set<String> keySet() {
        return getFieldsByKey().keySet();
    }

    @Override
    public @Nullable MergedField getSubField(String key) {
        return getFieldsByKey().getSubField(key);
    }

    @Override
    public List<String> getKeys() {
        return getFieldsByKey().getKeys();
    }

    @Override
    public boolean isEmpty() {
        return fields.length == 0;
    }

    public ExecutionPlan getExecutionPlan() {
        return executionPlan;
    }

    public GraphQLObjectType getObjectType() {
        return objectType;
    }

    /**
     * @return true if {@code __schema} or {@code __type} is selected, which can be forbidden
     */
    boolean hasSchemaFields() {
        return hasSchemaFields;
    }

    /**
     * @return the planned fields in the order of {@link #getKeys()}, or null if a field is not known to the schema
     */
    PlannedField @Nullable [] getPlannedFields() {
        PlannedField[] fields = plannedFields;
        if (fields == null && !unknownFields) {
            fields = executionPlan.planFields(objectType, this.fields);
            onlyPlainLeaves = fields != null && hasOnlyPlainLeaves(fields);
            plannedFields = fields;
            unknownFields = fields == null;
        }
        return fields;
    }

    /**
     * Only to be asked after {@link #getPlannedFields()}.
     *
     * @return true if every field is a scalar or enum that is just read from the source object
     */
    boolean hasOnlyPlainLeaves() {
        return onlyPlainLeaves;
    }

    private static boolean hasOnlyPlainLeaves(PlannedField[] fields) {
        for (PlannedField field : fields) {
            if (!field.isPlainRead || !field.isLeaf()) {
                return false;
            }
        }
        return true;
    }
}

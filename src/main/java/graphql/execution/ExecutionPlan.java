package graphql.execution;

import graphql.AssertException;
import graphql.EngineKeys;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.conditional.ConditionalNodeDecision;
import graphql.introspection.Introspection;
import graphql.language.FragmentDefinition;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.visibility.BlockedFields;
import graphql.schema.visibility.DefaultGraphqlFieldVisibility;
import graphql.schema.visibility.NoIntrospectionGraphqlFieldVisibility;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the engine works out about an operation while it runs, and needs to work out only once: the fields that are selected
 * for each combination of a composite field and a concrete object type.
 * <p>
 * A plan depends on the schema, the operation, the fragments and the variables in {@code @skip} and {@code @include}, which are already
 * applied, but on nothing else of the request.  It is safe to use from several threads, and an {@link OperationPlan} hands it to later requests.
 * <p>
 * Therefore nothing may get into it that a request can make up: it only knows the fields of the document and the object types of the schema.
 */
@Internal
@NullMarked
public class ExecutionPlan {

    private static final FieldCollector FIELD_COLLECTOR = new FieldCollector();

    // rough sizes in bytes of what is kept for each combination of a field and a type, and for each field below it
    private static final int SELECTION_SIZE = 250;
    private static final int FIELD_SIZE = 200;
    private static final int MERGED_FIELD_SIZE = 16;

    private final GraphQLSchema schema;
    private final @Nullable OperationDefinition operationDefinition;
    private final Map<String, FragmentDefinition> fragmentsByName;
    private final Map<String, @Nullable Object> variables;
    // of the whole document, or null if this is only for one request
    private final @Nullable AtomicInteger plannedSize;
    private final Map<MergedField, SelectionPlansOfField> plansByField = new ConcurrentHashMap<>();
    private volatile @Nullable SelectionPlan rootSelection;

    /**
     * @param variables   the variables of the request, or only those in {@code @skip} and {@code @include} if other requests are going to
     *                    use this plan
     * @param plannedSize the size of everything that is known about the document, or null if no other requests are going to use this plan
     */
    ExecutionPlan(GraphQLSchema schema, @Nullable OperationDefinition operationDefinition, Map<String, FragmentDefinition> fragmentsByName, Map<String, @Nullable Object> variables, @Nullable AtomicInteger plannedSize) {
        this.schema = schema;
        this.operationDefinition = operationDefinition;
        this.fragmentsByName = fragmentsByName;
        this.variables = variables;
        this.plannedSize = plannedSize;
    }

    boolean isFor(GraphQLSchema schema, @Nullable OperationDefinition operationDefinition, Map<String, FragmentDefinition> fragmentsByName, CoercedVariables variables) {
        return this.schema == schema && this.operationDefinition == operationDefinition && this.fragmentsByName == fragmentsByName
                && (plannedSize != null ? hasSameConditions(variables) : this.variables == variables.toMap());
    }

    private boolean hasSameConditions(CoercedVariables variables) {
        if (this.variables.isEmpty()) {
            return true;
        }
        for (Map.Entry<String, @Nullable Object> condition : this.variables.entrySet()) {
            if (!Objects.equals(condition.getValue(), variables.get(condition.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * A field that several fragments select can be merged in very many ways, and the values decide how many of them turn up.  So this can
     * grow a lot, see {@link OperationPlan}.
     */
    private void addSize(Map<String, MergedField> subFields) {
        if (plannedSize == null) {
            return;
        }
        int size = SELECTION_SIZE;
        for (MergedField field : subFields.values()) {
            size += FIELD_SIZE + MERGED_FIELD_SIZE * field.getFieldsCount();
        }
        plannedSize.addAndGet(size);
    }

    /**
     * To be called once for the arguments of each field that is kept.
     */
    void addSize(PreparedArguments arguments) {
        if (plannedSize != null) {
            plannedSize.addAndGet(arguments.getSize());
        }
    }

    /**
     * Collects the fields of the operation itself.
     *
     * @param executionContext the execution context
     * @param rootType         the root object type
     * @param selectionSet     the selection set of the operation
     *
     * @return the selected fields, as an {@link OwnSelectionSet} of a {@link SelectionPlan} if they can be shared
     */
    MergedSelectionSet collectRootFields(ExecutionContext executionContext, GraphQLObjectType rootType, SelectionSet selectionSet) {
        if (!canShareSelections(executionContext)) {
            return FIELD_COLLECTOR.collectFields(requestParameters(executionContext, rootType), selectionSet, executionContext.hasIncrementalSupport());
        }
        SelectionPlan plan = rootSelection;
        if (plan == null || plan.getObjectType() != rootType) {
            Map<String, MergedField> fields = FIELD_COLLECTOR.collectFields(sharedParameters(rootType), selectionSet).getSubFields();
            plan = new SelectionPlan(this, rootType, fields);
            addSize(fields);
            rootSelection = plan;
        }
        return new OwnSelectionSet(plan);
    }

    /**
     * Collects the sub fields of a field for an object type, or returns what was collected before.
     *
     * @param executionContext the execution context
     * @param field            the composite field
     * @param objectType       the object type the field has produced
     *
     * @return the selected fields, as an {@link OwnSelectionSet} of a {@link SelectionPlan} if they can be shared
     */
    MergedSelectionSet collectSubFields(ExecutionContext executionContext, MergedField field, GraphQLObjectType objectType) {
        SelectionPlansOfField plans = canShareSelections(executionContext) ? plansByField.get(field) : null;
        if (plans != null) {
            return new OwnSelectionSet(plans.get(objectType));
        }
        // either they can't be shared or a custom strategy has made up the field
        return FIELD_COLLECTOR.collectFields(requestParameters(executionContext, objectType), field, executionContext.hasIncrementalSupport());
    }

    /**
     * Only for fields that this plan has collected itself.
     */
    SelectionPlansOfField plansOf(MergedField field) {
        SelectionPlansOfField plans = plansByField.get(field);
        if (plans != null) {
            return plans;
        }
        return plansByField.computeIfAbsent(field, SelectionPlansOfField::new);
    }

    /**
     * Selections cannot be shared when a user callback decides about them, since it is asked for each object and may appear in the
     * context at any time, nor when they contain deferred fragments, since those are identified per object.
     *
     * @param executionContext the execution context
     *
     * @return true if the selected fields of an object are those of every other object of its type
     */
    static boolean canShareSelections(ExecutionContext executionContext) {
        GraphQLContext graphQLContext = executionContext.getGraphQLContext();
        return graphQLContext == null
                || !graphQLContext.mayHave(EngineKeys.CONDITIONAL_NODE_DECISION | EngineKeys.INCREMENTAL_SUPPORT)
                || !isDecidedByUser(executionContext) && !executionContext.hasIncrementalSupport();
    }

    static boolean isDecidedByUser(ExecutionContext executionContext) {
        GraphQLContext graphQLContext = executionContext.getGraphQLContext();
        return graphQLContext != null && graphQLContext.get(ConditionalNodeDecision.class) != null;
    }

    PlannedField @Nullable [] planFields(GraphQLObjectType objectType, MergedField[] mergedFields) {
        PlannedField[] fields = new PlannedField[mergedFields.length];
        boolean kept = isTypeOfSchema(objectType);
        for (int i = 0; i < fields.length; i++) {
            MergedField field = mergedFields[i];
            GraphQLFieldDefinition definition = findFieldDefinition(objectType, field.getName());
            if (definition == null) {
                return null;
            }
            fields[i] = new PlannedField(this, schema.getCodeRegistry(), objectType, field, definition, kept);
        }
        return fields;
    }

    /**
     * @return false if a type resolver has made up the type, perhaps a new one for each object, so that nothing may be kept for it
     */
    private boolean isTypeOfSchema(GraphQLObjectType objectType) {
        return schema.getType(objectType.getName()) == objectType;
    }

    private @Nullable GraphQLFieldDefinition findFieldDefinition(GraphQLObjectType objectType, String fieldName) {
        try {
            return Introspection.getFieldDefinition(schema, objectType, fieldName);
        } catch (AssertException e) {
            // an unknown field in a document that was not validated
            return null;
        }
    }

    /**
     * @return true if the definition of a field is always the same, which cannot be said when a user class decides which fields are visible
     */
    boolean hasStableFieldDefinitions() {
        Class<?> visibility = schema.getCodeRegistry().getFieldVisibility().getClass();
        return visibility == DefaultGraphqlFieldVisibility.class
                || visibility == BlockedFields.class
                || visibility == NoIntrospectionGraphqlFieldVisibility.class;
    }

    private FieldCollectorParameters requestParameters(ExecutionContext executionContext, GraphQLObjectType objectType) {
        return FieldCollectorParameters.newParameters()
                .schema(schema)
                .objectType(objectType)
                .fragments(fragmentsByName)
                .variables(executionContext.getCoercedVariables().toMap())
                .graphQLContext(executionContext.getGraphQLContext())
                .build();
    }

    private FieldCollectorParameters sharedParameters(GraphQLObjectType objectType) {
        return FieldCollectorParameters.newParameters()
                .schema(schema)
                .objectType(objectType)
                .fragments(fragmentsByName)
                .variables(variables)
                // no context, or else a decision that appears in it right now would be kept
                .graphQLContext(null)
                .build();
    }

    /**
     * The selections of one composite field, one for each object type it has produced.
     */
    final class SelectionPlansOfField {
        private final MergedField field;
        // most fields only ever produce one or two types, so these are found without a map
        private volatile @Nullable SelectionPlan first;
        private volatile @Nullable SelectionPlan second;
        private volatile @Nullable Map<GraphQLObjectType, SelectionPlan> others;

        private SelectionPlansOfField(MergedField field) {
            this.field = field;
        }

        SelectionPlan get(GraphQLObjectType objectType) {
            SelectionPlan plan = first;
            if (plan != null && plan.getObjectType() == objectType) {
                return plan;
            }
            plan = second;
            if (plan != null && plan.getObjectType() == objectType) {
                return plan;
            }
            plan = findOther(objectType);
            return plan != null ? plan : collect(objectType);
        }

        private @Nullable SelectionPlan findOther(GraphQLObjectType objectType) {
            Map<GraphQLObjectType, SelectionPlan> others = this.others;
            return others == null ? null : others.get(objectType);
        }

        private synchronized SelectionPlan collect(GraphQLObjectType objectType) {
            SelectionPlan first = this.first;
            SelectionPlan second = this.second;
            if (first != null && first.getObjectType() == objectType) {
                return first;
            }
            if (second != null && second.getObjectType() == objectType) {
                return second;
            }
            SelectionPlan other = findOther(objectType);
            if (other != null) {
                return other;
            }
            Map<String, MergedField> subFields = FIELD_COLLECTOR.collectFields(sharedParameters(objectType), field).getSubFields();
            SelectionPlan plan = new SelectionPlan(ExecutionPlan.this, objectType, subFields);
            if (!isTypeOfSchema(objectType)) {
                return plan;
            }
            addSize(subFields);
            if (first == null) {
                this.first = plan;
                return plan;
            }
            if (second == null) {
                this.second = plan;
                return plan;
            }
            Map<GraphQLObjectType, SelectionPlan> others = this.others;
            if (others == null) {
                this.others = others = new ConcurrentHashMap<>();
            }
            others.put(objectType, plan);
            return plan;
        }
    }
}

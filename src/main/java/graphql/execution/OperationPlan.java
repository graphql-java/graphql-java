package graphql.execution;

import com.google.common.collect.ImmutableMap;
import graphql.Internal;
import graphql.language.Argument;
import graphql.language.Directive;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.VariableReference;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.Directives.IncludeDirective;
import static graphql.Directives.SkipDirective;

/**
 * One operation of a {@link DocumentPlan} with the {@link ExecutionPlan}s of earlier requests for it.
 * <p>
 * The selected fields depend on the variables in {@code @skip} and {@code @include}, so there is a plan for each combination of their values,
 * up to a limit for their number and for the size of all plans of the document.  Requests with yet another combination make a plan for themselves.
 */
@Internal
@NullMarked
final class OperationPlan {

    private static final int MAX_PLANS = 16;
    private static final int MAX_CONDITIONAL_VARIABLES = Long.SIZE;

    // rough sizes in bytes of an operation, of an execution plan before it is used, and of a variable in it
    private static final int SIZE = 250;
    private static final int EXECUTION_PLAN_SIZE = 350;
    private static final int CONDITION_SIZE = 50;

    private final GraphQLSchema schema;
    private final OperationDefinition operationDefinition;
    private final ImmutableMap<String, FragmentDefinition> fragmentsByName;
    // of the whole document, or null if this is only for one request
    private final @Nullable AtomicInteger plannedSize;
    // null if there are too many
    private final String @Nullable [] conditionalVariables;
    // the key has a bit for each of the variables
    private final Map<Long, ExecutionPlan> executionPlans = new ConcurrentHashMap<>(4);

    OperationPlan(GraphQLSchema schema, OperationDefinition operationDefinition, ImmutableMap<String, FragmentDefinition> fragmentsByName, @Nullable AtomicInteger plannedSize) {
        this.schema = schema;
        this.operationDefinition = operationDefinition;
        this.fragmentsByName = fragmentsByName;
        this.plannedSize = plannedSize;
        this.conditionalVariables = plannedSize != null ? findConditionalVariables(operationDefinition, fragmentsByName) : null;
        if (plannedSize != null) {
            plannedSize.addAndGet(SIZE);
        }
    }

    OperationDefinition getOperationDefinition() {
        return operationDefinition;
    }

    ImmutableMap<String, FragmentDefinition> getFragmentsByName() {
        return fragmentsByName;
    }

    ExecutionPlan getExecutionPlan(CoercedVariables variables) {
        ExecutionPlan plan = plannedSize != null ? getReusedPlan(variables, plannedSize) : null;
        return plan != null ? plan : new ExecutionPlan(schema, operationDefinition, fragmentsByName, variables.toMap(), null);
    }

    private @Nullable ExecutionPlan getReusedPlan(CoercedVariables variables, AtomicInteger plannedSize) {
        String[] names = conditionalVariables;
        if (names == null) {
            return null;
        }
        long key = 0;
        for (int i = 0; i < names.length; i++) {
            Object value = variables.get(names[i]);
            if (!(value instanceof Boolean)) {
                // not a valid request, it fails when the field is reached
                return null;
            }
            if ((Boolean) value) {
                key |= 1L << i;
            }
        }
        int size = plannedSize.get();
        if (size > DocumentPlanCache.MAX_DOCUMENT_SIZE) {
            // most likely it has fields that are merged in ever new ways
            return null;
        }
        ExecutionPlan plan = executionPlans.get(key);
        if (plan != null) {
            return plan;
        }
        int count = executionPlans.size();
        // half, so that the plans that are there have room to grow
        if (count >= MAX_PLANS || count > 0 && size + size / count > DocumentPlanCache.MAX_DOCUMENT_SIZE / 2) {
            return null;
        }
        Map<String, @Nullable Object> conditions = new LinkedHashMap<>();
        for (String name : names) {
            conditions.put(name, variables.get(name));
        }
        ExecutionPlan newPlan = new ExecutionPlan(schema, operationDefinition, fragmentsByName, conditions, plannedSize);
        ExecutionPlan other = executionPlans.putIfAbsent(key, newPlan);
        if (other != null) {
            return other;
        }
        plannedSize.addAndGet(EXECUTION_PLAN_SIZE + CONDITION_SIZE * names.length);
        return newPlan;
    }

    private static String @Nullable [] findConditionalVariables(OperationDefinition operationDefinition, Map<String, FragmentDefinition> fragmentsByName) {
        Set<String> variables = new LinkedHashSet<>();
        Set<String> visitedFragments = new HashSet<>();
        Deque<SelectionSet> selectionSets = new ArrayDeque<>();
        addSelectionSet(selectionSets, operationDefinition.getSelectionSet());
        while (!selectionSets.isEmpty()) {
            for (Selection<?> selection : selectionSets.pop().getSelections()) {
                if (selection instanceof Field) {
                    Field field = (Field) selection;
                    addConditionalVariables(variables, field.getDirectives());
                    addSelectionSet(selectionSets, field.getSelectionSet());
                } else if (selection instanceof InlineFragment) {
                    InlineFragment inlineFragment = (InlineFragment) selection;
                    addConditionalVariables(variables, inlineFragment.getDirectives());
                    addSelectionSet(selectionSets, inlineFragment.getSelectionSet());
                } else if (selection instanceof FragmentSpread) {
                    FragmentSpread fragmentSpread = (FragmentSpread) selection;
                    addConditionalVariables(variables, fragmentSpread.getDirectives());
                    FragmentDefinition fragment = fragmentsByName.get(fragmentSpread.getName());
                    if (fragment != null && visitedFragments.add(fragmentSpread.getName())) {
                        addConditionalVariables(variables, fragment.getDirectives());
                        addSelectionSet(selectionSets, fragment.getSelectionSet());
                    }
                }
            }
        }
        return variables.size() > MAX_CONDITIONAL_VARIABLES ? null : variables.toArray(new String[0]);
    }

    private static void addSelectionSet(Deque<SelectionSet> selectionSets, @Nullable SelectionSet selectionSet) {
        if (selectionSet != null) {
            selectionSets.push(selectionSet);
        }
    }

    private static void addConditionalVariables(Set<String> variables, List<Directive> directives) {
        for (Directive directive : directives) {
            if (!directive.getName().equals(SkipDirective.getName()) && !directive.getName().equals(IncludeDirective.getName())) {
                continue;
            }
            for (Argument argument : directive.getArguments()) {
                if (argument.getValue() instanceof VariableReference) {
                    variables.add(((VariableReference) argument.getValue()).getName());
                }
            }
        }
    }
}

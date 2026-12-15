package graphql.execution;

import graphql.Internal;
import graphql.language.Argument;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Document;
import graphql.language.Node;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.SelectionSetContainer;
import graphql.language.VariableReference;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;

/** A document and operation identity, including fragments, with bounded Boolean selection variants. */
@Internal
@NullMarked
public final class PlannedOperation {
    private static final int MAX_CONDITIONS = 3;
    private static final String[] UNCONDITIONAL = new String[0];
    private final Document document;
    private final OperationDefinition operation;
    private final PlannedCompilation compilation = new PlannedCompilation();
    private final String @Nullable [] conditionNames;
    private final AtomicReferenceArray<@Nullable PlannedSelectionSet> variants;

    public PlannedOperation(ExecutionContext context) {
        document = context.getDocument();
        operation = context.getOperationDefinition();
        conditionNames = conditions(document);
        variants = new AtomicReferenceArray<>(conditionNames == null ? 0 : 1 << conditionNames.length);
    }

    public boolean matches(ExecutionContext context) {
        return document == context.getDocument() && operation == context.getOperationDefinition();
    }

    public PlannedSelectionSet select(ExecutionContext context, Function<PlannedCompilation, PlannedSelectionSet> compile) {
        int slot = variant(context.getCoercedVariables());
        if (slot < 0) {
            PlannedExecutionTrace.record(context, "bypass");
            return compile.apply(new PlannedCompilation());
        }
        PlannedSelectionSet existing = variants.get(slot);
        if (existing != null) {
            PlannedExecutionTrace.record(context, "hit");
            return existing;
        }
        PlannedExecutionTrace.record(context, "miss");
        PlannedSelectionSet created = compile.apply(compilation);
        compilation.enable();
        PlannedSelectionSet winner = variants.compareAndExchange(slot, null, created);
        return winner == null ? created : winner;
    }

    private int variant(CoercedVariables variables) {
        if (conditionNames == null) {
            return -1;
        }
        int bits = 0;
        for (String name : conditionNames) {
            Object value = variables.get(name);
            if (!(value instanceof Boolean flag)) {
                return -1;
            }
            bits = (bits << 1) | (flag ? 1 : 0);
        }
        return bits;
    }

    // Scan executable directive locations, including fragment and variable definitions. Avoid
    // allocating a child list for every AST node or traversing potentially large input literals.
    private static String @Nullable [] conditions(Document document) {
        Set<String> names = new LinkedHashSet<>();
        Deque<Node<?>> remaining = new ArrayDeque<>();
        for (Node<?> definition : document.getDefinitions()) {
            remaining.push(definition);
        }
        while (!remaining.isEmpty()) {
            Node<?> node = remaining.pop();
            if (!(node instanceof DirectivesContainer<?> container) || !addConditions(container, names)) {
                return null;
            }
            if (node instanceof OperationDefinition operation) {
                remaining.addAll(operation.getVariableDefinitions());
            }
            if (node instanceof SelectionSetContainer<?> parent) {
                addSelections(remaining, parent.getSelectionSet());
            }
        }
        return names.isEmpty() ? UNCONDITIONAL : names.toArray(String[]::new);
    }

    private static void addSelections(Deque<Node<?>> remaining, @Nullable SelectionSet selections) {
        if (selections == null) {
            return;
        }
        for (Node<?> field : selections.getSelections()) {
            remaining.push(field);
        }
    }

    private static boolean addConditions(DirectivesContainer<?> container, Set<String> names) {
        for (Directive directive : container.getDirectives()) {
            if (!addCondition(directive, names)) {
                return false;
            }
        }
        return true;
    }

    private static boolean addCondition(Directive directive, Set<String> names) {
        if (!directive.getName().equals("include") && !directive.getName().equals("skip")) {
            return false;
        }
        Argument argument = directive.getArgument("if");
        if (argument == null) {
            return false;
        }
        if (argument.getValue() instanceof VariableReference variable) {
            names.add(variable.getName());
            return names.size() <= MAX_CONDITIONS;
        }
        return argument.getValue() instanceof BooleanValue;
    }
}

package graphql.execution;

import graphql.Internal;
import graphql.schema.DataFetchingEnvironmentImpl;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import static graphql.Assert.assertNotNull;

/**
 * An object is visited synchronously, even when its field values are asynchronous.
 * Only materialize a list element's public path and step hierarchy if a resolver or error needs them.
 * Async continuations capture the resulting parameters, never the mutable frame.
 */
@Internal
@NullMarked
public final class PlannedFrame {
    private final PlannedSelectionSet selection;
    private final @Nullable PlannedFrame parent;
    private final @Nullable PlannedField incoming;
    private @Nullable Object source;
    private @Nullable Object fetched;
    private int index = -1;
    private @Nullable PlannedGetters first;
    private @Nullable PlannedGetters second;
    private @Nullable ExecutionStrategyParameters parameters;
    private boolean materialized;
    private @Nullable PlannedRow row;
    private @Nullable DataFetchingEnvironmentImpl prototype;

    public PlannedFrame(PlannedSelectionSet selection, ExecutionStrategyParameters parameters) {
        this.selection = selection;
        this.parent = null;
        this.incoming = null;
        this.parameters = parameters;
        this.source = parameters.getSource();
        this.materialized = true;
    }

    // Keep a synchronous link until a resolver, an observer or a failure needs the public hierarchy.
    public PlannedFrame(PlannedSelectionSet selection, PlannedFrame parent, PlannedField incoming,
                        @Nullable Object fetched, Object source) {
        this.selection = selection;
        this.parent = parent;
        this.incoming = incoming;
        this.fetched = fetched;
        this.source = source;
    }

    /** Only the synchronous list cursor is reused. A materialized element always owns its path and source. */
    public void moveTo(ExecutionStrategyParameters list, int index, @Nullable Object fetched, Object source) {
        this.materialized = false;
        this.row = null;
        this.parameters = list;
        this.index = index;
        this.fetched = fetched;
        this.source = source;
    }

    // Bind at most two concrete Java classes during a single batch. No source, getter or
    // application class escapes to the cached selection. Other classes use normal lookup.
    public @Nullable PlannedGetters getters(Object value) {
        if (index < 0) {
            return null;
        }
        if (first == null || !first.isCurrent()) {
            first = new PlannedGetters(selection, value);
        }
        if (first.matches(value)) {
            return first;
        }
        if (second == null || !second.isCurrent()) {
            second = new PlannedGetters(selection, value);
        }
        return second.matches(value) ? second : null;
    }

    public boolean isListCursor() {
        return index >= 0 && !materialized;
    }

    public DataFetchingEnvironmentImpl environment(ExecutionContext context, PlannedField field, PlannedEnvironment metadata) {
        DataFetchingEnvironmentImpl environment = snapshot().environment(context, field, metadata, prototype);
        if (prototype == null) {
            prototype = environment;
        }
        return environment;
    }

    public PlannedRow snapshot() {
        if (row == null) {
            row = new PlannedRow(selection, assertNotNull(parameters), index, fetched, source);
        }
        return row;
    }

    // Per-level dispatch reads just the level and alternative call context. An index changes neither.
    public ExecutionStrategyParameters dispatchParameters(ExecutionContext context, ExecutionStepInfoFactory factory) {
        return isListCursor() ? assertNotNull(parameters) : parameters(context, factory);
    }

    public PlannedSelectionSet getSelection() {
        return selection;
    }

    public @Nullable Object getSource() {
        return source;
    }

    public ResultPath path(ExecutionContext context, ExecutionStepInfoFactory factory) {
        return isListCursor() ? assertNotNull(parameters).getPath().segment(index) : parameters(context, factory).getPath();
    }

    public ExecutionStrategyParameters fieldParameters(PlannedField field, ExecutionContext context, ExecutionStepInfoFactory factory) {
        return field.parameters(parameters(context, factory));
    }

    public ExecutionStrategyParameters parameters(ExecutionContext context, ExecutionStepInfoFactory factory) {
        if (materialized) {
            return assertNotNull(parameters);
        }
        if (row != null) {
            return row.parameters(factory);
        }
        ExecutionStrategyParameters current = parent == null
                ? elementParameters(factory, assertNotNull(parameters), index, fetched)
                : childParameters(context, factory, parent, assertNotNull(incoming));
        ExecutionStrategyParameters result = objectParameters(current, selection, source);
        parameters = result;
        materialized = true;
        return result;
    }

    public static ExecutionStrategyParameters objectParameters(ExecutionStrategyParameters current, PlannedSelectionSet selection, @Nullable Object source) {
        ExecutionStepInfo step = current.getExecutionStepInfo();
        if (step.getUnwrappedNonNullType() != selection.getParent()) {
            step = step.changeTypeWithPreservedNonNull(selection.getParent());
        }
        return current.transform(step, selection, source);
    }

    private ExecutionStrategyParameters childParameters(ExecutionContext context, ExecutionStepInfoFactory factory,
                                                        PlannedFrame owner, PlannedField field) {
        ExecutionStrategyParameters child = owner.fieldParameters(field, context, factory);
        ExecutionStepInfo step = factory.createExecutionStepInfo(context, child, assertNotNull(field.getDefinition()), owner.selection.getParent());
        return child.transform(step, FetchedValue.getLocalContext(fetched, child.getLocalContext()), FetchedValue.getFetchedValue(fetched));
    }

    public static ExecutionStrategyParameters elementParameters(ExecutionStepInfoFactory factory, ExecutionStrategyParameters list,
                                                                int index, @Nullable Object fetched) {
        ResultPath path = list.getPath().segment(index);
        ExecutionStepInfo step = factory.newExecutionStepInfoForListElement(list.getExecutionStepInfo(), path);
        return list.transform(step, path, FetchedValue.getLocalContext(fetched, list.getLocalContext()), FetchedValue.getFetchedValue(fetched));
    }
}

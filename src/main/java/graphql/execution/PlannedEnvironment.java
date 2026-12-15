package graphql.execution;

import graphql.Internal;
import graphql.execution.directives.QueryDirectives;
import graphql.execution.directives.QueryDirectivesImpl;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.DataFetchingFieldSelectionSetImpl;
import graphql.schema.GraphQLFieldDefinition;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;

/**
 * Metadata for one resolver invocation. The parameters are an immutable snapshot, even when the
 * surrounding list cursor moves on. A resolver may retain its environment or pass it to another thread.
 */
@Internal
@NullMarked
public final class PlannedEnvironment implements Supplier<ExecutionStepInfo> {
    private final ExecutionStrategy strategy;
    private final ExecutionContext context;
    private final GraphQLFieldDefinition definition;
    private final @Nullable PlannedRow row;
    private final @Nullable PlannedField field;
    private @Nullable ExecutionStrategyParameters parameters;
    private @Nullable ExecutionStepInfo step;
    private @Nullable DataFetchingFieldSelectionSet selectedFields;
    private @Nullable QueryDirectives directives;

    public PlannedEnvironment(ExecutionStrategy strategy, ExecutionContext context, GraphQLFieldDefinition definition,
                              ExecutionStrategyParameters parameters) {
        this.strategy = strategy;
        this.context = context;
        this.definition = definition;
        this.parameters = parameters;
        this.row = null;
        this.field = null;
    }

    public PlannedEnvironment(ExecutionStrategy strategy, ExecutionContext context, PlannedField field, PlannedRow row) {
        this.strategy = strategy;
        this.context = context;
        this.definition = assertNotNull(field.getDefinition());
        this.field = field;
        this.row = row;
    }

    public synchronized ExecutionStrategyParameters parameters() {
        if (parameters == null) {
            parameters = assertNotNull(field).parameters(assertNotNull(row).parameters(strategy.executionStepInfoFactory));
        }
        return parameters;
    }

    @Override
    public synchronized ExecutionStepInfo get() {
        if (step == null) {
            ExecutionStrategyParameters current = parameters();
            step = strategy.createExecutionStepInfo(context, current, definition,
                    current.getExecutionStepInfo().getUnwrappedNonNullTypeAs());
        }
        return step;
    }

    public synchronized DataFetchingFieldSelectionSet selectionSet() {
        if (selectedFields == null) {
            selectedFields = DataFetchingFieldSelectionSetImpl.newCollector(context.getGraphQLSchema(), definition.getType(),
                    strategy.getNormalizedField(context, parameters(), this));
        }
        return selectedFields;
    }

    public synchronized QueryDirectives queryDirectives() {
        if (directives == null) {
            directives = new QueryDirectivesImpl(assertNotNull(parameters().getField()), context.getGraphQLSchema(),
                    context.getCoercedVariables(), context.getNormalizedVariables(), context.getGraphQLContext(), context.getLocale());
        }
        return directives;
    }
}

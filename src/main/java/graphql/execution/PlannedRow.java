package graphql.execution;

import graphql.Internal;
import graphql.schema.DataFetchingEnvironmentImpl;
import graphql.schema.GraphQLFieldDefinition;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import static graphql.Assert.assertNotNull;

/**
 * A stable snapshot of one list item, shared by sibling resolvers. The mutable cursor never escapes.
 * A resolver may inspect the environment on another thread after all remaining rows have been read.
 */
@Internal
@NullMarked
public final class PlannedRow {
    private final PlannedSelectionSet selection;
    private final ExecutionStrategyParameters list;
    private final int index;
    private final @Nullable Object fetched;
    private final @Nullable Object source;
    private @Nullable ExecutionStrategyParameters parameters;

    public PlannedRow(PlannedSelectionSet selection, ExecutionStrategyParameters list, int index, @Nullable Object fetched, @Nullable Object source) {
        this.selection = selection;
        this.list = list;
        this.index = index;
        this.fetched = fetched;
        this.source = source;
    }

    public DataFetchingEnvironmentImpl environment(ExecutionContext context, PlannedField field, PlannedEnvironment metadata,
                                                   @Nullable DataFetchingEnvironmentImpl prototype) {
        GraphQLFieldDefinition definition = assertNotNull(field.getDefinition());
        Object local = FetchedValue.getLocalContext(fetched, list.getLocalContext());
        if (prototype != null) {
            return prototype.forListField(metadata, field.getField(), definition, source, local);
        }
        return (DataFetchingEnvironmentImpl) DataFetchingEnvironmentImpl.newDataFetchingEnvironment(context)
                .source(source)
                .localContext(local)
                .fieldDefinition(definition)
                .mergedField(field.getField())
                .fieldType(definition.getType())
                .parentType(selection.getParent())
                .plannedEnvironment(metadata)
                .alternativeCallContext(list.getAlternativeCallContext())
                .level(list.getPath().getLevel() + 1)
                .build();
    }

    public synchronized ExecutionStrategyParameters parameters(ExecutionStepInfoFactory factory) {
        if (parameters == null) {
            ExecutionStrategyParameters element = PlannedFrame.elementParameters(factory, list, index, fetched);
            parameters = PlannedFrame.objectParameters(element, selection, source);
        }
        return parameters;
    }
}

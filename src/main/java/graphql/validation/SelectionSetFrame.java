package graphql.validation;

import graphql.Internal;
import graphql.language.FragmentSpread;
import graphql.language.Selection;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLFieldDefinition;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * A selection set being traversed by {@link OperationValidator}, and what to restore when it is finished. The frames of one
 * traversal are linked and used again for every selection set at the same depth.
 */
@Internal
@NullMarked
final class SelectionSetFrame {
    final @Nullable SelectionSetFrame outer;
    private @Nullable SelectionSetFrame inner;

    List<Selection> selections = Collections.emptyList();
    int nextSelection;
    /**
     * True if the owner of the selection set, a field or a fragment, has added its name to the query path.
     */
    boolean named;
    @Nullable GraphQLCompositeType outerParentType;
    @Nullable GraphQLFieldDefinition outerFieldDefinition;

    // --- only for fragments that are visited because of a spread ---
    @Nullable FragmentSpread spread;
    @Nullable ValidatedFragment fragment;
    long fieldOccurrencesBefore;
    int incompleteOccurrencesBefore;
    int operationScopedNodesBefore;

    SelectionSetFrame(@Nullable SelectionSetFrame outer) {
        this.outer = outer;
    }

    SelectionSetFrame inner() {
        SelectionSetFrame frame = inner;
        if (frame == null) {
            frame = new SelectionSetFrame(this);
            inner = frame;
        }
        return frame;
    }
}

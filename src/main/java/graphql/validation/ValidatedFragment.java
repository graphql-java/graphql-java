package graphql.validation;

import graphql.Internal;
import graphql.language.FragmentDefinition;
import graphql.schema.GraphQLType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * What validation knows about one fragment definition of the document.
 */
@Internal
@NullMarked
final class ValidatedFragment {
    static final long UNKNOWN_OCCURRENCES = -1;

    final FragmentDefinition definition;
    /**
     * The type in the type condition, or null if the schema has no such type.
     */
    final @Nullable GraphQLType type;

    // --- operation-scoped traversal ---
    /**
     * The number of the last operation that followed a spread of this fragment.
     */
    int visitedInOperation;
    /**
     * The fields selected by this fragment, counting nested fragments each time they are spread. Known once the fragment has
     * been traversed without meeting a cycle or a missing fragment.
     */
    long fieldOccurrences = UNKNOWN_OCCURRENCES;
    /**
     * True if neither this fragment nor those it spreads have anything that operation-scoped rules look at, apart from
     * the number of fields.
     */
    boolean onlyFields;

    // --- merged fields ---
    /**
     * The last selection level that collected the fields of this fragment.
     */
    int collectedInLevel;

    ValidatedFragment(FragmentDefinition definition, @Nullable GraphQLType type) {
        this.definition = definition;
        this.type = type;
    }
}

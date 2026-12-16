package graphql.validation;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;

/**
 * What {@link MergedFieldsPreCheck} remembers about the merged selections below one group of fields.
 */
@Internal
@NullMarked
final class MergedFieldsSummary {
    /**
     * The walks that have finished, a combination of {@link MergedFieldsPreCheck#SAME_SHAPE} and {@link MergedFieldsPreCheck#COMMON_PARENTS}.
     */
    int walks;
    boolean inProgress;
    long fieldCount;
    int depth;
    int coordinates;
}

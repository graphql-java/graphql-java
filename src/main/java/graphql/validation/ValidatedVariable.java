package graphql.validation;

import graphql.Internal;
import graphql.language.VariableDefinition;
import graphql.schema.GraphQLType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A variable of the operation being validated.
 */
@Internal
@NullMarked
final class ValidatedVariable {
    final VariableDefinition definition;
    /**
     * The declared type, or null if the schema has no such type.
     */
    final @Nullable GraphQLType type;
    boolean used;

    ValidatedVariable(VariableDefinition definition, @Nullable GraphQLType type, boolean used) {
        this.definition = definition;
        this.type = type;
        this.used = used;
    }
}

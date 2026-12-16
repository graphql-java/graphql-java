package graphql.execution;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.language.Argument;
import graphql.language.NullValue;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.scalar.GraphqlBooleanCoercing;
import graphql.scalar.GraphqlFloatCoercing;
import graphql.scalar.GraphqlIDCoercing;
import graphql.scalar.GraphqlIntCoercing;
import graphql.scalar.GraphqlStringCoercing;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.InputValueWithState;
import graphql.schema.visibility.GraphqlFieldVisibility;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Set;

import static graphql.schema.GraphQLTypeUtil.isNonNull;
import static graphql.schema.GraphQLTypeUtil.unwrapNonNull;

/**
 * One argument definition matched with what the document provides for it. See {@link PreparedArguments}.
 */
@Internal
@NullMarked
final class PreparedArgument {
    /**
     * These have no side effects, always give the same result and return immutable values. The classes are compared exactly
     * because applications may replace a standard scalar with their own.
     */
    private static final Set<Class<?>> PURE_COERCINGS = Set.of(GraphqlBooleanCoercing.class, GraphqlFloatCoercing.class,
            GraphqlIDCoercing.class, GraphqlIntCoercing.class, GraphqlStringCoercing.class);
    private static final Object NOT_CONSTANT = new Object();

    final GraphQLArgument definition;
    final String name;
    final boolean nonNull;
    final boolean provided;
    final @Nullable Value<?> value;
    final @Nullable String variableName;
    final boolean hasDefault;
    /**
     * The coerced literal, or the coerced default if there is no literal. A variable that has a value takes precedence.
     */
    final @Nullable Object constant;
    final boolean checkOneOf;
    /**
     * True if an {@link graphql.execution.values.InputInterceptor} may be asked when the argument is evaluated.
     */
    final boolean interceptable;

    PreparedArgument(GraphQLArgument definition, @Nullable Argument argument, GraphqlFieldVisibility fieldVisibility) {
        GraphQLType type = definition.getType();
        this.definition = definition;
        this.name = definition.getName();
        this.nonNull = isNonNull(type);
        this.provided = argument != null;
        this.value = argument == null ? null : argument.getValue();
        this.variableName = value instanceof VariableReference ? ((VariableReference) value).getName() : null;
        this.hasDefault = definition.hasSetDefaultValue();
        this.checkOneOf = value != null && ValuesResolverOneOfValidation.canFail(type, value);
        if (value != null && variableName == null) {
            this.constant = constantOf(InputValueWithState.newLiteralValue(value), fieldVisibility);
            this.interceptable = constant == NOT_CONSTANT && !isLeaf(type);
        } else {
            this.constant = constantOf(definition.getArgumentDefaultValue(), fieldVisibility);
            this.interceptable = definition.getArgumentDefaultValue().isExternal() || (constant == NOT_CONSTANT && !isLeaf(type));
        }
    }

    boolean hasConstant() {
        return constant != NOT_CONSTANT;
    }

    boolean isConstant() {
        if (variableName != null) {
            return false;
        }
        return isAbsent() ? !nonNull : hasConstant() && !checkOneOf && (!provided || value != null);
    }

    boolean dependsOnlyOnVariables() {
        return variableName != null ? !hasDefault || hasConstant() : isConstant();
    }

    boolean isAbsent() {
        return !provided && !hasDefault;
    }

    private static boolean isLeaf(GraphQLType type) {
        GraphQLType nullable = unwrapNonNull(type);
        return nullable instanceof GraphQLScalarType || nullable instanceof GraphQLEnumType;
    }

    private @Nullable Object constantOf(InputValueWithState input, GraphqlFieldVisibility fieldVisibility) {
        if (input.isNotSet()) {
            return NOT_CONSTANT;
        }
        if (input.isInternal()) {
            return input.getValue();
        }
        if (input.isLiteral() && input.getValue() instanceof NullValue) {
            return null;
        }
        if (!isPure(unwrapNonNull(definition.getType()))) {
            return NOT_CONSTANT;
        }
        try {
            return ValuesResolverConversion.defaultValueToInternalValue(null, fieldVisibility, input, definition.getType(), GraphQLContext.getDefault(), Locale.ROOT);
        } catch (RuntimeException e) {
            // evaluate it each time, so that the error is raised where and as often as it is without preparation
            return NOT_CONSTANT;
        }
    }

    private static boolean isPure(GraphQLType type) {
        return type instanceof GraphQLEnumType
                || (type instanceof GraphQLScalarType && PURE_COERCINGS.contains(((GraphQLScalarType) type).getCoercing().getClass()));
    }
}

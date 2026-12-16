package graphql.execution;

import graphql.Internal;
import graphql.Scalars;
import graphql.schema.Coercing;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * An output type with its wrappers taken apart, so that completing a value does not have to look at them again.
 */
@Internal
@NullMarked
final class PlannedType {

    enum Kind {
        LIST, SCALAR, ENUM, OBJECT, ABSTRACT
    }

    final Kind kind;
    final boolean nonNull;
    /** the type without its non-null wrapper */
    final GraphQLType type;
    final @Nullable PlannedType elementType;
    final @Nullable Coercing<?, ?> coercing;
    /** for some of the built-in scalars, the class of the values that serializing does not change */
    final @Nullable Class<?> serializedClass;
    final @Nullable GraphQLEnumType enumType;
    final @Nullable GraphQLObjectType objectType;
    /** only for an abstract type */
    final @Nullable PlannedTypeResolution typeResolution;

    PlannedType(GraphQLOutputType declaredType) {
        this.nonNull = GraphQLTypeUtil.isNonNull(declaredType);
        this.type = GraphQLTypeUtil.unwrapNonNull(declaredType);
        this.elementType = type instanceof GraphQLList ? new PlannedType((GraphQLOutputType) ((GraphQLList) type).getWrappedType()) : null;
        this.coercing = type instanceof GraphQLScalarType ? ((GraphQLScalarType) type).getCoercing() : null;
        this.serializedClass = serializedClassOf(coercing);
        this.enumType = type instanceof GraphQLEnumType ? (GraphQLEnumType) type : null;
        this.objectType = type instanceof GraphQLObjectType ? (GraphQLObjectType) type : null;
        this.kind = elementType != null ? Kind.LIST
                : coercing != null ? Kind.SCALAR
                : enumType != null ? Kind.ENUM
                : objectType != null ? Kind.OBJECT
                : Kind.ABSTRACT;
        this.typeResolution = kind == Kind.ABSTRACT ? new PlannedTypeResolution() : null;
    }

    private static @Nullable Class<?> serializedClassOf(@Nullable Coercing<?, ?> coercing) {
        if (coercing == Scalars.GraphQLString.getCoercing() || coercing == Scalars.GraphQLID.getCoercing()) {
            return String.class;
        }
        if (coercing == Scalars.GraphQLInt.getCoercing()) {
            return Integer.class;
        }
        return coercing == Scalars.GraphQLBoolean.getCoercing() ? Boolean.class : null;
    }

    boolean isComposite() {
        return elementType != null ? elementType.isComposite() : kind == Kind.OBJECT || kind == Kind.ABSTRACT;
    }
}

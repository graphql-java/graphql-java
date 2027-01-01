package graphql.schema;

import graphql.AssertException;
import graphql.PublicApi;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import static graphql.Assert.assertNotNull;
import static graphql.Assert.assertShouldNeverHappen;

/**
 * Finds the element of a schema that a {@link SchemaCoordinate} refers to.
 */
@PublicApi
@NullMarked
public class SchemaCoordinateResolver {

    /**
     * Resolves a coordinate as the specification defines it.
     * <p>
     * An element that does not exist gives null, but the element that contains it must exist.  So {@code User.unknown} gives null
     * if there is a type {@code User}, and otherwise throws an exception.
     *
     * @param schema     the schema to look in
     * @param coordinate the coordinate of the element
     *
     * @return the type, field, input field, enum value, argument or directive, or null if it does not exist
     *
     * @throws AssertException if the containing element does not exist, or cannot contain such an element
     */
    public static @Nullable GraphQLNamedSchemaElement resolveSchemaCoordinate(GraphQLSchema schema, SchemaCoordinate coordinate) {
        String directiveName = coordinate.getDirectiveName();
        if (directiveName != null) {
            return resolveDirective(schema, coordinate, directiveName);
        }
        String typeName = assertNotNull(coordinate.getTypeName());
        GraphQLNamedType type = (GraphQLNamedType) schema.getType(typeName);
        String memberName = coordinate.getMemberName();
        if (memberName == null) {
            return type;
        }
        assertNotNull(type, "The type of the schema coordinate '%s' does not exist", coordinate);
        String argumentName = coordinate.getArgumentName();
        if (argumentName == null) {
            return resolveMember(type, memberName, coordinate);
        }
        return resolveFieldArgument(type, memberName, argumentName, coordinate);
    }

    private static @Nullable GraphQLNamedSchemaElement resolveDirective(GraphQLSchema schema, SchemaCoordinate coordinate, String directiveName) {
        GraphQLDirective directive = schema.getDirective(directiveName);
        String argumentName = coordinate.getArgumentName();
        if (argumentName == null) {
            return directive;
        }
        return assertNotNull(directive, "The directive of the schema coordinate '%s' does not exist", coordinate).getArgument(argumentName);
    }

    private static @Nullable GraphQLNamedSchemaElement resolveMember(GraphQLNamedType type, String memberName, SchemaCoordinate coordinate) {
        if (type instanceof GraphQLEnumType) {
            return ((GraphQLEnumType) type).getValue(memberName);
        }
        if (type instanceof GraphQLInputObjectType) {
            return ((GraphQLInputObjectType) type).getField(memberName);
        }
        if (type instanceof GraphQLImplementingType) {
            return ((GraphQLImplementingType) type).getFieldDefinition(memberName);
        }
        return assertShouldNeverHappen("The type of the schema coordinate '%s' has no fields, input fields or enum values", coordinate);
    }

    private static @Nullable GraphQLNamedSchemaElement resolveFieldArgument(GraphQLNamedType type, String fieldName, String argumentName, SchemaCoordinate coordinate) {
        if (!(type instanceof GraphQLImplementingType)) {
            return assertShouldNeverHappen("The type of the schema coordinate '%s' is not an object or interface type", coordinate);
        }
        GraphQLFieldDefinition field = ((GraphQLImplementingType) type).getFieldDefinition(fieldName);
        return assertNotNull(field, "The field of the schema coordinate '%s' does not exist", coordinate).getArgument(argumentName);
    }
}

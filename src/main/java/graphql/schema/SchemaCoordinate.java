package graphql.schema;

import graphql.PublicApi;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

import static graphql.Assert.assertValidName;

/**
 * A schema coordinate uniquely identifies an element of a schema: a named type, a field, an input field, an enum value,
 * a field argument, a directive or a directive argument.
 * <p>
 * {@link #toString()} returns the syntax of the specification, for example {@code Query.user(id:)}.
 *
 * @see <a href="https://spec.graphql.org/draft/#sec-Schema-Coordinates">Schema Coordinates</a>
 */
@PublicApi
@NullMarked
public class SchemaCoordinate {

    private final @Nullable String typeName;
    private final @Nullable String memberName;
    private final @Nullable String directiveName;
    private final @Nullable String argumentName;

    private SchemaCoordinate(@Nullable String typeName, @Nullable String memberName, @Nullable String directiveName, @Nullable String argumentName) {
        this.typeName = typeName;
        this.memberName = memberName;
        this.directiveName = directiveName;
        this.argumentName = argumentName;
    }

    /**
     * @param typeName the name of the type
     *
     * @return the coordinate of a named type, for example {@code User}
     */
    public static SchemaCoordinate typeCoordinate(String typeName) {
        return new SchemaCoordinate(assertValidName(typeName), null, null, null);
    }

    /**
     * @param typeName   the name of the object, interface, input object or enum type
     * @param memberName the name of the field, input field or enum value
     *
     * @return the coordinate of a member of a type, for example {@code User.name}
     */
    public static SchemaCoordinate memberCoordinate(String typeName, String memberName) {
        return new SchemaCoordinate(assertValidName(typeName), assertValidName(memberName), null, null);
    }

    /**
     * @param typeName     the name of the object or interface type
     * @param fieldName    the name of the field
     * @param argumentName the name of the argument
     *
     * @return the coordinate of a field argument, for example {@code Query.user(id:)}
     */
    public static SchemaCoordinate argumentCoordinate(String typeName, String fieldName, String argumentName) {
        return new SchemaCoordinate(assertValidName(typeName), assertValidName(fieldName), null, assertValidName(argumentName));
    }

    /**
     * @param directiveName the name of the directive, without the {@code @}
     *
     * @return the coordinate of a directive, for example {@code @deprecated}
     */
    public static SchemaCoordinate directiveCoordinate(String directiveName) {
        return new SchemaCoordinate(null, null, assertValidName(directiveName), null);
    }

    /**
     * @param directiveName the name of the directive, without the {@code @}
     * @param argumentName  the name of the argument
     *
     * @return the coordinate of a directive argument, for example {@code @deprecated(reason:)}
     */
    public static SchemaCoordinate directiveArgumentCoordinate(String directiveName, String argumentName) {
        return new SchemaCoordinate(null, null, assertValidName(directiveName), assertValidName(argumentName));
    }

    /**
     * @return the name of the type, or null if this is the coordinate of a directive or a directive argument
     */
    public @Nullable String getTypeName() {
        return typeName;
    }

    /**
     * @return the name of the field, input field or enum value, or null if this coordinate has none
     */
    public @Nullable String getMemberName() {
        return memberName;
    }

    /**
     * @return the name of the directive without the {@code @}, or null if this coordinate has none
     */
    public @Nullable String getDirectiveName() {
        return directiveName;
    }

    /**
     * @return the name of the field argument or directive argument, or null if this coordinate has none
     */
    public @Nullable String getArgumentName() {
        return argumentName;
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        SchemaCoordinate that = (SchemaCoordinate) o;
        return Objects.equals(typeName, that.typeName) &&
                Objects.equals(memberName, that.memberName) &&
                Objects.equals(directiveName, that.directiveName) &&
                Objects.equals(argumentName, that.argumentName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(typeName, memberName, directiveName, argumentName);
    }

    @Override
    public String toString() {
        String element = directiveName != null ? "@" + directiveName : String.valueOf(typeName);
        String member = memberName != null ? "." + memberName : "";
        String argument = argumentName != null ? "(" + argumentName + ":)" : "";
        return element + member + argument;
    }
}

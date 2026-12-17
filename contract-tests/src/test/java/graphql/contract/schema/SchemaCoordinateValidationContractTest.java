package graphql.contract.schema;

import graphql.AssertException;
import graphql.Internal;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLObjectType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

import static graphql.Scalars.GraphQLFloat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class SchemaCoordinateValidationContractTest {
    private static final GraphQLFieldDefinition FIELD = GraphQLFieldDefinition.newFieldDefinition()
            .name("Bar").type(GraphQLFloat).build();
    private static final GraphQLObjectType TYPE = GraphQLObjectType.newObject().name("Foo").field(FIELD).build();

    @Test
    public void requiresParentContainerWhenCreatingCoordinatesFromTypes() {
        assertThat(catchThrowable(() -> FieldCoordinates.coordinates(null, FIELD))).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void requiresFieldDefinitionWhenCreatingCoordinatesFromTypes() {
        assertThat(catchThrowable(() -> FieldCoordinates.coordinates(TYPE, (GraphQLFieldDefinition) null)))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    public void validatesTypedCoordinates() {
        assertInvalid(FieldCoordinates.coordinates(container(null), FIELD));
        assertInvalid(FieldCoordinates.coordinates(container(""), FIELD));

        var valid = FieldCoordinates.coordinates(TYPE, FIELD);
        valid.assertValidNames();

        assertNames(valid, "Foo", "Bar");
    }

    @Test
    public void retainsNamesOfUnvalidatedTypedCoordinates() {
        assertNames(FieldCoordinates.coordinates(container(null), FIELD), null, "Bar");
        assertNames(FieldCoordinates.coordinates(container(""), FIELD), "", "Bar");
        assertNames(FieldCoordinates.coordinates(TYPE, FIELD), "Foo", "Bar");
    }

    @Test
    public void validatesCoordinateNames() {
        invalidStringCoordinates().forEach(SchemaCoordinateValidationContractTest::assertInvalid);

        var valid = FieldCoordinates.coordinates("Foo", "Bar");
        valid.assertValidNames();

        assertNames(valid, "Foo", "Bar");
    }

    @Test
    public void retainsUnvalidatedCoordinateNames() {
        assertNames(FieldCoordinates.coordinates((String) null, "Bar"), null, "Bar");
        assertNames(FieldCoordinates.coordinates("Foo", null), "Foo", null);
        assertNames(FieldCoordinates.coordinates((String) null, null), null, null);
        assertNames(FieldCoordinates.coordinates("InvalidParent;", "Bar"), "InvalidParent;", "Bar");
        assertNames(FieldCoordinates.coordinates("Foo", "InvalidField;"), "Foo", "InvalidField;");
        assertNames(FieldCoordinates.coordinates("InvalidParent;", "InvalidField;"), "InvalidParent;", "InvalidField;");
        assertNames(FieldCoordinates.coordinates("Foo", "Bar"), "Foo", "Bar");
    }

    @Test
    public void validatesSystemCoordinateFieldNames() {
        assertInvalid(FieldCoordinates.systemCoordinates(null));
        assertInvalid(FieldCoordinates.systemCoordinates("Invalid"));

        var valid = FieldCoordinates.systemCoordinates("__Foo");
        valid.assertValidNames();

        assertNames(valid, null, "__Foo");
    }

    @Test
    public void retainsUnvalidatedSystemCoordinateFieldNames() {
        Arrays.asList(null, "Invalid", "__Foo").forEach(name ->
                assertNames(FieldCoordinates.systemCoordinates(name), null, name));
    }

    private static List<FieldCoordinates> invalidStringCoordinates() {
        return List.of(FieldCoordinates.coordinates((String) null, "Bar"),
                FieldCoordinates.coordinates("Foo", null), FieldCoordinates.coordinates((String) null, null),
                FieldCoordinates.coordinates("InvalidParent;", "Bar"), FieldCoordinates.coordinates("Foo", "InvalidField;"),
                FieldCoordinates.coordinates("InvalidParent;", "InvalidField;"));
    }

    private static GraphQLFieldsContainer container(@Nullable String name) {
        return (GraphQLFieldsContainer) Proxy.newProxyInstance(GraphQLFieldsContainer.class.getClassLoader(),
                new Class<?>[]{GraphQLFieldsContainer.class},
                (proxy, method, args) -> method.getName().equals("getName") ? name : method.invoke(TYPE, args));
    }

    private static void assertInvalid(FieldCoordinates coordinates) {
        assertThat(catchThrowable(coordinates::assertValidNames)).isInstanceOf(AssertException.class);
    }

    private static void assertNames(FieldCoordinates coordinates, @Nullable String type, @Nullable String field) {
        assertThat(coordinates.getTypeName()).isEqualTo(type);
        assertThat(coordinates.getFieldName()).isEqualTo(field);
    }
}

package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLUnionType;
import graphql.schema.GraphqlTypeComparatorEnvironment;
import graphql.schema.GraphqlTypeComparatorRegistry;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static graphql.schema.GraphqlTypeComparatorEnvironment.newEnvironment;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaElementOrderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-element-order-documents.yaml");
    private static final String SDL = DOCUMENTS.text("sdl");
    private static final GraphQLSchema BY_NAME = schema(GraphqlTypeComparatorRegistry.BY_NAME_REGISTRY);
    private static final GraphQLSchema AS_IS = schema(GraphqlTypeComparatorRegistry.AS_IS_REGISTRY);

    @ParameterizedTest(name = "parent type {0}")
    @ValueSource(classes = GraphQLObjectType.class)
    @NullSource
    public void acceptsComparatorEnvironmentsWithOrWithoutParent(Class<? extends GraphQLSchemaElement> parentType) {
        var environment = environment(parentType);

        assertThat(environment.getParentType()).isEqualTo(parentType);
        assertThat(environment.getElementType()).isEqualTo(GraphQLFieldDefinition.class);
    }

    @Test
    public void comparesComparatorEnvironmentParentsForEquality() {
        var withParent = environment(GraphQLObjectType.class);
        var withoutParent = environment(null);

        assertThat(withParent).isEqualTo(environment(GraphQLObjectType.class)).isNotEqualTo(withoutParent);
        assertThat(withoutParent).isEqualTo(environment(null)).isNotEqualTo(withParent);
    }

    @Test
    public void hashesComparatorEnvironmentParents() {
        var withParent = environment(GraphQLObjectType.class);
        var withoutParent = environment(null);

        assertThat(withParent.hashCode()).isEqualTo(environment(GraphQLObjectType.class).hashCode())
                .isNotEqualTo(withoutParent.hashCode());
        assertThat(withoutParent.hashCode()).isEqualTo(environment(null).hashCode());
    }

    @Test
    public void copiesComparatorEnvironments() {
        var original = environment(GraphQLObjectType.class);
        var copy = newEnvironment(original).build();

        assertThat(copy.getElementType()).isEqualTo(original.getElementType());
        assertThat(copy.getParentType()).isEqualTo(original.getParentType());
    }

    @Test
    public void transformsComparatorEnvironments() {
        var original = environment(GraphQLObjectType.class);
        var withoutParent = original.transform(builder -> builder.parentType(null));
        var withoutElement = original.transform(builder -> builder.elementType(null));

        assertThat(original.getParentType()).isEqualTo(GraphQLObjectType.class);
        assertThat(original.getElementType()).isEqualTo(GraphQLFieldDefinition.class);
        assertThat(withoutParent.getParentType()).isNull();
        assertThat(withoutParent.getElementType()).isEqualTo(GraphQLFieldDefinition.class);
        assertThat(withoutElement.getParentType()).isEqualTo(GraphQLObjectType.class);
        assertThat(withoutElement.getElementType()).isNull();
    }

    @Test
    public void sortsTypesInTheSchemaListAndMap() {
        var expected = List.of("Bar", "Boolean", "EnumType", "Foo", "InputType", "Query", "String", "XInterface", "XUnion",
                "YInterface", "ZInterface", "ZType", "__Directive", "__DirectiveLocation", "__EnumValue", "__Field",
                "__InputValue", "__Schema", "__Type", "__TypeKind");

        assertThat(BY_NAME.getAllTypesAsList()).extracting(GraphQLNamedSchemaElement::getName).containsExactlyElementsOf(expected);
        assertThat(BY_NAME.getTypeMap().values()).extracting(GraphQLNamedSchemaElement::getName).containsExactlyElementsOf(expected);
        assertThat(BY_NAME.getTypeMap().keySet()).containsExactlyElementsOf(expected);
    }

    @Test
    public void ordersObjectAndInterfaceFields() {
        assertNames(BY_NAME.getQueryType().getFieldDefinitions(), "xField", "yField", "zField");
        assertNames(AS_IS.getQueryType().getFieldDefinitions(), "zField", "yField", "xField");
        assertNames(((GraphQLInterfaceType) BY_NAME.getType("YInterface")).getFieldDefinitions(), "xField", "yField", "zField");
        assertNames(((GraphQLInterfaceType) AS_IS.getType("YInterface")).getFieldDefinitions(), "zField", "yField", "xField");
    }

    @Test
    public void ordersUnionMembers() {
        assertNames(((GraphQLUnionType) BY_NAME.getType("XUnion")).getTypes(), "Bar", "Foo");
        assertNames(((GraphQLUnionType) AS_IS.getType("XUnion")).getTypes(), "Foo", "Bar");
    }

    @Test
    public void ordersImplementedInterfaces() {
        assertNames(BY_NAME.getObjectType("Foo").getInterfaces(), "XInterface", "YInterface", "ZInterface");
        assertNames(AS_IS.getObjectType("Foo").getInterfaces(), "YInterface", "XInterface", "ZInterface");
    }

    @Test
    public void ordersArguments() {
        assertNames(BY_NAME.getQueryType().getFieldDefinition("zField").getArguments(), "xArg", "yArg", "zArg");
        assertNames(AS_IS.getQueryType().getFieldDefinition("zField").getArguments(), "zArg", "yArg", "xArg");
    }

    @Test
    public void ordersEnumValues() {
        assertNames(((GraphQLEnumType) BY_NAME.getType("EnumType")).getValues(), "x", "y", "z");
        assertNames(((GraphQLEnumType) AS_IS.getType("EnumType")).getValues(), "z", "y", "x");
    }

    @Test
    public void ordersInputObjectFields() {
        assertNames(((GraphQLInputObjectType) BY_NAME.getType("InputType")).getFieldDefinitions(), "xInput", "yInput", "zInput");
        assertNames(((GraphQLInputObjectType) AS_IS.getType("InputType")).getFieldDefinitions(), "zInput", "xInput", "yInput");
    }

    private static GraphqlTypeComparatorEnvironment environment(Class<? extends GraphQLSchemaElement> parentType) {
        return newEnvironment().parentType(parentType).elementType(GraphQLFieldDefinition.class).build();
    }

    private static GraphQLSchema schema(GraphqlTypeComparatorRegistry comparators) {
        var wiring = RuntimeWiring.newRuntimeWiring().comparatorRegistry(comparators)
                .wiringFactory(new ValidationFixtureWiring(Map.of())).build();
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
    }

    private static void assertNames(Iterable<? extends GraphQLSchemaElement> elements, String... names) {
        assertThat(elements).extracting(element -> ((GraphQLNamedSchemaElement) element).getName()).containsExactly(names);
    }
}

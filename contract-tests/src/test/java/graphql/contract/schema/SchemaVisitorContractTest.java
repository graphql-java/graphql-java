package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaVisitorCallbacks;
import graphql.contract.helper.SchemaVisitorRecorder;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.schema.SchemaTraverser;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static graphql.schema.FieldCoordinates.coordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaVisitorContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-visitor-documents.yaml");
    @Test
    @DisplayName("will visit things")
    public void case4177() {
        var schema = schema(DOCUMENTS.text("case4177-schema"));
        var visitor = new SchemaVisitorRecorder();
        new SchemaTraverser().depthFirstFullSchema(visitor.toTypeVisitor(), schema);

        assertThat(visitor.getSchema()).isSameAs(schema);
        assertThat(visitor.getTypes().get("Query")).isInstanceOf(GraphQLObjectType.class);
        assertThat(visitor.getLeaves().get("directive")).isInstanceOf(GraphQLDirective.class);
        assertThat(visitor.getLeaves().get("directive.directiveArgument:String")).isInstanceOf(GraphQLArgument.class);
        assertThat(visitor.getLeaves().get("@object.directive")).isInstanceOf(GraphQLAppliedDirective.class);
        assertThat(visitor.getLeaves().get("@directive.directiveArgument:String")).isInstanceOf(GraphQLAppliedDirectiveArgument.class);
        assertThat(visitor.getTypes().get("EnumTypeA")).isInstanceOf(GraphQLEnumType.class);
        assertThat(visitor.getLeaves().get("EnumTypeA.enumDefA")).isInstanceOf(GraphQLEnumValueDefinition.class);
        assertThat(visitor.getLeaves().get("EnumTypeA.enumDefB")).isInstanceOf(GraphQLEnumValueDefinition.class);
        assertThat(visitor.getTypes().get("InputObjectTypeA")).isInstanceOf(GraphQLInputObjectType.class);
        assertThat(visitor.getTypes().get("InputObjectTypeB")).isInstanceOf(GraphQLInputObjectType.class);
        assertThat(visitor.getLeaves().get("InputObjectTypeA.fieldA:String")).isInstanceOf(GraphQLInputObjectField.class);
        assertThat(visitor.getTypes().get("InterfaceTypeA")).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(visitor.getLeaves().get("InterfaceTypeA.fieldA:String")).isInstanceOf(GraphQLFieldDefinition.class);
        assertThat(visitor.getTypes().get("ObjectTypeA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(visitor.getTypes().get("ObjectTypeB")).isInstanceOf(GraphQLObjectType.class);
        assertThat(visitor.getLeaves().get("ObjectTypeA.fieldA:String")).isInstanceOf(GraphQLFieldDefinition.class);
        assertThat(visitor.getTypes().get("String")).isInstanceOf(GraphQLScalarType.class);
        assertThat(visitor.getTypes().get("UnionTypeA")).isInstanceOf(GraphQLUnionType.class);
        var fieldX = schema.getFieldDefinition(coordinates("ObjectTypeX", "fieldX"));
        var fieldXArg = fieldX.getArgument("arg");
        assertThat(toNames(fieldXArg, visitor.getPaths().get(fieldXArg))).containsExactly(
                "arg",
                "fieldX", "ObjectTypeX", "ObjectTypeX!", "[ObjectTypeX!]", "[ObjectTypeX!]!",
                "fieldAToX", "ObjectTypeA", "ObjectTypeA!", "[ObjectTypeA!]", "[ObjectTypeA!]!",
                "object", "Query");
        var argInputType = GraphQLInputObjectType.class.cast(fieldXArg.getType());
        var inputFieldA = argInputType.getFieldDefinition("fieldA");
        assertThat(toNames(inputFieldA, visitor.getPaths().get(inputFieldA))).containsExactly(
                "fieldA", "InputObjectTypeA", "arg",
                "fieldX", "ObjectTypeX", "ObjectTypeX!", "[ObjectTypeX!]", "[ObjectTypeX!]!",
                "fieldAToX", "ObjectTypeA", "ObjectTypeA!", "[ObjectTypeA!]", "[ObjectTypeA!]!",
                "object", "Query");
    }

    @Test
    @DisplayName("can transform schemas via this pattern")
    public void case4178() {
        var sdl = DOCUMENTS.text("case4178-schema");
        var schema = schema(sdl);
        var schemaVisitor = new SchemaVisitorCallbacks().object((objectType, environment) -> {
            var name = objectType.getName();
            if (!name.startsWith("x")) {
                return environment.ok();
            }
            return environment.changeNode(objectType.transform(builder -> builder.name(capitalize(name.substring(1)))));
        });
        var newSchema = new SchemaTransformer().transform(schema, schemaVisitor.toTypeVisitor());

        assertThat(newSchema.getType("Foo")).isInstanceOf(GraphQLObjectType.class);
        assertThat(newSchema.getType("Bar")).isInstanceOf(GraphQLObjectType.class);
    }

    @Test
    @DisplayName("can change things at the schema element level and its does not continue")
    public void case4179() {
        var sdl = DOCUMENTS.text("case4178-schema");
        var schema = schema(sdl);
        var visitedObjects = new ArrayList<String>();
        var schemaVisitor = new SchemaVisitorCallbacks()
                .element((element, environment) -> {
                    if (element instanceof GraphQLObjectType objectType && objectType.getName().startsWith("x")) {
                        return environment.changeNode(objectType.transform(builder -> builder.name("Y" + objectType.getName().substring(1))));
                    }
                    return environment.ok();
                })
                .object((objectType, environment) -> {
                    visitedObjects.add(objectType.getName());
                    return environment.ok();
                });
        var newSchema = new SchemaTransformer().transform(schema, schemaVisitor.toTypeVisitor());

        assertThat(newSchema.getType("Yfoo")).isInstanceOf(GraphQLObjectType.class);
        assertThat(newSchema.getType("Ybar")).isInstanceOf(GraphQLObjectType.class);
        assertThat(visitedObjects.stream().anyMatch(name -> name.startsWith("x"))).isFalse();
    }

    @Test
    @DisplayName("can quit visitation")
    public void case4180() {
        var visited = new ArrayList<String>();
        var schemaVisitor = new SchemaVisitorCallbacks().element((element, environment) -> {
            var name = GraphQLTypeUtil.simplePrint(element);
            if (!name.toLowerCase(Locale.ROOT).startsWith("x")) {
                return environment.ok();
            }
            visited.add(name);
            return name.contains("Quit") ? environment.quit() : environment.ok();
        });
        var sdl = DOCUMENTS.text("case4180-schema");
        var schema = schema(sdl);
        new SchemaTransformer().transform(schema,schemaVisitor.toTypeVisitor());

        assertThat(visited).isEqualTo(List.of("xField", "xQuit"));
    }

    private static List<String> toNames(GraphQLSchemaElement start, List<GraphQLSchemaElement> leadingElements) {
        return Stream.concat(Stream.of(start), leadingElements.stream()).map(GraphQLTypeUtil::simplePrint).toList();
    }

    private static String capitalize(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }
}

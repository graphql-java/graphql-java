package graphql.contract.schema;

import graphql.AssertException;
import graphql.Directives;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaNodeEditor;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.Directive;
import graphql.language.SchemaExtensionDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.LightDataFetcher;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.util.TraversalControl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLNonNull.nonNull;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.util.TreeTransformerUtil.changeNode;
import static graphql.util.TreeTransformerUtil.deleteNode;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaBuilderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-builder-documents.yaml");
    @Test
    @DisplayName("isPossibleType when wrong abstract type is passed expect exception")
    public void case3268() {
        var starWarsSchema = schema(DOCUMENTS.text("case3268-schema"));
        var humanType = starWarsSchema.getObjectType("Human");

        RuntimeException failure = null;
        try {
            starWarsSchema.isPossibleType(humanType, humanType);
        } catch (RuntimeException exception) {
            failure = exception;
        }
        assertThat(failure).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("schema builder copies extension definitions")
    public void case3270() {
        var schemaBuilder = basicSchemaBuilder();
        var newDirective = Directive.newDirective().name("pizza").build();
        var extension = SchemaExtensionDefinition.newSchemaExtensionDefinition().directive(newDirective).build();
        var oldSchema = schemaBuilder.extensionDefinitions(List.of(extension)).build();
        var newSchema = GraphQLSchema.newSchema(oldSchema).build();

        assertThat(oldSchema.getExtensionDefinitions().size()).isEqualTo(1);
        assertThat(newSchema.getExtensionDefinitions().size()).isEqualTo(1);
        assertThat(oldSchema.getExtensionDefinitions().get(0).getDirectives().get(0).getName()).isEqualTo("pizza");
        assertThat(newSchema.getExtensionDefinitions().get(0).getDirectives().get(0).getName()).isEqualTo("pizza");
    }

    @Test
    @DisplayName("all built-in directives are always present")
    public void case3271() {
        var schemaBuilder = basicSchemaBuilder();
        var schema = schemaBuilder.build();

        assertThat(schema.getDirectives().size()).isEqualTo(7);
        assertThat(schema.getDirective("include")).isNotNull();
        assertThat(schema.getDirective("skip")).isNotNull();
        assertThat(schema.getDirective("deprecated")).isNotNull();
        assertThat(schema.getDirective("specifiedBy")).isNotNull();
        assertThat(schema.getDirective("oneOf")).isNotNull();
        assertThat(schema.getDirective("defer")).isNotNull();
        assertThat(schema.getDirective("experimental_disableErrorPropagation")).isNotNull();
        schema = schema.transform(builder -> {});

        assertThat(schema.getDirectives().size()).isEqualTo(7);
        schema = basicSchemaBuilder().clearDirectives().build();

        assertThat(schema.getDirectives().size()).isEqualTo(7);
        schema = basicSchemaBuilder().clearDirectives()
                .additionalDirective(GraphQLDirective.newDirective()
                        .name("custom")
                        .validLocations(DirectiveLocation.FIELD)
                        .build())
                .build();

        assertThat(schema.getDirectives().size()).isEqualTo(8);
        assertThat(schema.getDirective("custom")).isNotNull();
    }

    @Test
    @DisplayName("same directive instance can be added multiple times")
    public void case3273() {
        var directive = directive("myDir", DirectiveLocation.FIELD);
        var schema = basicSchemaBuilder()
                .additionalDirective(directive)
                .additionalDirective(directive)
                .build();

        assertThat(schema.getDirective("myDir")).isEqualTo(directive);
        assertThat(schema.getDirectives().stream().filter(candidate -> candidate.getName().equals("myDir")).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("additionalDirectives accepts collection")
    public void case3274() {
        var directive1 = directive("dir1", DirectiveLocation.FIELD);
        var directive2 = directive("dir2", DirectiveLocation.OBJECT);
        var schema = basicSchemaBuilder()
                .additionalDirectives(List.of(directive1, directive2))
                .build();

        assertThat(schema.getDirective("dir1")).isEqualTo(directive1);
        assertThat(schema.getDirective("dir2")).isEqualTo(directive2);
    }

    @Test
    @DisplayName("additionalDirectives accepts deprecated set overload")
    public void case3275() {
        var directive1 = directive("setDir1", DirectiveLocation.FIELD);
        var directive2 = directive("setDir2", DirectiveLocation.OBJECT);
        Set<GraphQLDirective> directives = new LinkedHashSet<>();
        directives.add(directive1);
        directives.add(directive2);
        var schema = basicSchemaBuilder()
                .additionalDirectives(directives)
                .build();

        assertThat(schema.getDirective("setDir1")).isEqualTo(directive1);
        assertThat(schema.getDirective("setDir2")).isEqualTo(directive2);
    }

    @Test
    @DisplayName("clearDirectives supports replacing non-built-in directives in a schema transform")
    public void case3277() {
        var originalDirective = GraphQLDirective.newDirective()
                .name("custom")
                .description("v1")
                .validLocations(DirectiveLocation.FIELD)
                .build();
        var schema = basicSchemaBuilder()
                .additionalDirective(originalDirective)
                .build();
        assertThat(schema.getDirectives().size()).isEqualTo(8);
        var replacementDirective = GraphQLDirective.newDirective()
                .name("custom")
                .description("v2")
                .validLocations(DirectiveLocation.FIELD)
                .build();
        var nonBuiltIns = schema.getDirectives().stream()
                .filter(candidate -> !Directives.isBuiltInDirective(candidate))
                .map(candidate -> candidate.getName().equals("custom") ? replacementDirective : candidate)
                .toList();
        var newSchema = schema.transform(builder -> builder.clearDirectives().additionalDirectives(nonBuiltIns));

        assertThat(newSchema.getDirectives().size()).isEqualTo(8);
        assertThat(newSchema.getDirective("include")).isNotNull();
        assertThat(newSchema.getDirective("skip")).isNotNull();
        assertThat(newSchema.getDirective("deprecated")).isNotNull();
        assertThat(newSchema.getDirective("custom").getDescription()).isEqualTo("v2");
    }

    @Test
    @DisplayName("clearDirectives then adding directives gives expected ordering")
    public void case3278() {
        var nonStandard = GraphQLDirective.newDirective()
                .name("custom")
                .validLocations(DirectiveLocation.FIELD)
                .build();
        var skipWithCustomDesc = Directives.SkipDirective.transform(builder -> builder.description("custom skip description"));
        var schema = basicSchemaBuilder()
                .clearDirectives()
                .additionalDirective(nonStandard)
                .additionalDirective(skipWithCustomDesc)
                .build();

        var names = schema.getDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList();
        assertThat(names).isEqualTo(List.of("include", "deprecated", "specifiedBy", "oneOf", "defer", "experimental_disableErrorPropagation", "custom", "skip"));
        assertThat(schema.getDirective("skip").getDescription()).isEqualTo("custom skip description");
    }

    @Test
    @DisplayName("clear additional types works as expected")
    public void case3279() {
        var schemaBuilder = basicSchemaBuilder();
        var schema = schemaBuilder.build();

        assertThat(schema.getAdditionalTypes().size()).isEqualTo(0);
        schema = schemaBuilder.clearAdditionalTypes().build();

        assertThat(schema.getAdditionalTypes()).isEmpty();
        var additional1TypeName = "Additional1";
        var additional2TypeName = "Additional2";
        var fieldName = "field";
        var additionalType1 = newObject()
                .name(additional1TypeName)
                .field(newFieldDefinition()
                        .name(fieldName)
                        .type(GraphQLString))
                .build();
        var additionalType2 = newObject()
                .name("Additional2")
                .field(newFieldDefinition()
                        .name(fieldName)
                        .type(GraphQLString))
                .build();
        var additional1Coordinates = FieldCoordinates.coordinates(additionalType1, fieldName);
        DataFetcher<Object> basicDataFetcher = environment -> null;
        GraphQLCodeRegistry codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(additional1Coordinates, basicDataFetcher)
                .build();
        schema = schemaBuilder
                .clearAdditionalTypes()
                .additionalType(additionalType1)
                .codeRegistry(codeRegistry)
                .build();

        assertThat(schema.getAdditionalTypes().size()).isEqualTo(1);
        var additional2Coordinates = FieldCoordinates.coordinates(additional2TypeName, fieldName);
        var expandedRegistry = codeRegistry.transform(builder -> builder.dataFetcher(additional2Coordinates, basicDataFetcher));
        schema = schema.transform(builder -> builder.additionalType(additionalType2).codeRegistry(expandedRegistry));

        assertThat(schema.getAdditionalTypes().size()).isEqualTo(2);
    }

    @Test
    @DisplayName("getType works as expected")
    public void case3280() {
        var sdl = DOCUMENTS.text("case3280-schema");
        var schema = schema(sdl);

        assertThat(schema.containsType("Pet")).isTrue();
        assertThat(schema.containsType("Dog")).isTrue();
        assertThat(schema.containsType("Elephant")).isFalse();
        assertThat(schema.getType("Pet")).isNotNull();
        GraphQLInterfaceType petType = schema.getTypeAs("Pet");
        assertThat(petType.getName()).isEqualTo("Pet");
        GraphQLObjectType dogType = schema.getTypeAs("Dog");
        assertThat(dogType.getName()).isEqualTo("Dog");
    }

    @Test
    @DisplayName("issue with type references when original type is transformed away")
    public void case3281() {
        var sdl = DOCUMENTS.text("case3281-schema");
        var schema = schema(sdl);
        var fields = schema.getQueryType().getFieldDefinitions().stream().filter(field -> field.getName().equals("a")).toList();
        var transformed = schema.transform(builder -> builder.query(schema.getQueryType().transform(query -> query.replaceFields(fields))));

        assertThat(transformed.containsType("B")).isTrue();
    }

    @Test
    @DisplayName("can change types via SchemaTransformer and visitor")
    public void case3282() {
        var sdl = DOCUMENTS.text("case3282-schema");
        var schema = schema(sdl);
        var visitor = new SchemaNodeEditor().object((node, context) -> {
            if (!node.getName().equals("Query")) {
                return TraversalControl.CONTINUE;
            }
            var fields = node.getFieldDefinitions().stream().filter(field -> field.getName().equals("a")).toList();
            return changeNode(context, node.transform(builder -> builder.replaceFields(fields)));
        });
        GraphQLSchema transformedSchema = SchemaTransformer.transformSchema(schema, visitor);

        assertThat(transformedSchema.containsType("B")).isTrue();
    }

    @Test
    @DisplayName("fields edited from type references should still built valid schemas")
    public void case3283() {
        var typeB = newObject().name("B")
                .field(newFieldDefinition().name("a").type(typeRef("A")))
                .field(newFieldDefinition().name("b").type(typeRef("B")))
                .build();
        var typeAFieldB = newFieldDefinition().name("b").type(typeRef("B")).build();
        var typeA = newObject().name("A")
                .field(typeAFieldB)
                .build();
        var inputTypeY = newInputObject().name("InputTypeY")
                .field(newInputObjectField().name("in2").type(GraphQLString))
                .build();
        var inputFieldOfY = newInputObjectField().name("inY").type(typeRef("InputTypeY")).build();
        var inputTypeZ = newInputObject().name("InputTypeZ")
                .field(inputFieldOfY)
                .build();
        var inputTypeX = newInputObject().name("InputTypeX")
                .field(newInputObjectField().name("inX").type(GraphQLString))
                .build();
        GraphQLArgument argOfX = newArgument().name("argOfX").type(typeRef("InputTypeX")).build();
        GraphQLArgument argOfZ = newArgument().name("argOfZ").type(inputTypeZ).build();
        var typeC = newObject().name("C")
                .field(newFieldDefinition().name("f1").type(GraphQLString).argument(argOfX))
                .field(newFieldDefinition().name("f2").type(GraphQLString).argument(argOfZ))
                .build();
        var queryType = newObject().name("Query")
                .field(newFieldDefinition().name("a").type(typeA))
                .field(newFieldDefinition().name("c").type(typeC))
                .build();
        var initialSchema = GraphQLSchema.newSchema().query(queryType)
                .additionalType(typeB).additionalType(inputTypeX).additionalType(inputTypeY).build();
        var schema = GraphQLSchema.newSchema(initialSchema).clearAdditionalTypes().build();

        assertThat(schema.getType("A")).isNotNull();
        assertThat(schema.getType("B")).isNotNull();
        assertThat(schema.getType("InputTypeX")).isNotNull();
        assertThat(schema.getType("InputTypeY")).isNotNull();
        assertThat(schema.getType("InputTypeZ")).isNotNull();
    }

    @Test
    @DisplayName("list and non nulls work when direct references are edited")
    public void case3284() {
        var typeX = newObject().name("TypeX")
                .field(newFieldDefinition().name("f1").type(GraphQLString))
                .build();
        var queryType = newObject().name("Query")
                .field(newFieldDefinition().name("direct").type(typeX))
                .field(newFieldDefinition().name("indirectNonNull").type(nonNull(typeRef("TypeX"))))
                .field(newFieldDefinition().name("indirectList").type(GraphQLList.list(nonNull(typeRef("TypeX")))))
                .build();
        var schema = GraphQLSchema.newSchema().query(queryType).build();

        assertThat(schema.getType("TypeX")).isNotNull();
        var visitor = new SchemaNodeEditor().field((node, context) -> node.getName().equals("direct")
                ? deleteNode(context) : TraversalControl.CONTINUE);
        GraphQLSchema transformedSchema = SchemaTransformer.transformSchema(schema, visitor);

        assertThat(transformedSchema.getType("TypeX")).isNotNull();
    }

    @Test
    @DisplayName("cheap transform without types transformation works")
    public void case3285() {
        var sdl = DOCUMENTS.text("case3285-schema");
        DataFetcher<Object> nameDF = environment -> "name";
        var originalSchema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.newRuntimeWiring().type("Dog", builder -> builder.dataFetcher("name", nameDF)).build());
        var originalCodeRegistry = originalSchema.getCodeRegistry();

        assertThat(originalSchema.getDescription()).isEqualTo("a schema involving pets");
        assertThat(originalSchema.containsType("Dog")).isTrue();
        assertThat(originalSchema.containsType("Elephant")).isFalse();
        assertThat(originalCodeRegistry.getDataFetcher(originalSchema.getObjectType("Dog"), originalSchema.getObjectType("Dog").getField("name"))).isSameAs(nameDF);
        var newRegistry = originalCodeRegistry.transform(builder -> builder.clearDataFetchers());
        var newSchema = originalSchema.transformWithoutTypes(builder -> builder.description("A new home for pets").codeRegistry(newRegistry));

        assertThat(newSchema.getDescription()).isEqualTo("A new home for pets");
        assertThat(newSchema.containsType("Dog")).isTrue();
        assertThat(newSchema.containsType("Elephant")).isFalse();
        var dogType = newSchema.getObjectType("Dog");
        assertThat(dogType).isSameAs(originalSchema.getObjectType("Dog"));
        assertThat(newRegistry).isEqualTo(newSchema.getCodeRegistry());
        assertThat(newRegistry).isNotEqualTo(originalCodeRegistry);
        var newDF = newRegistry.getDataFetcher(dogType, dogType.getField("name"));
        assertThat(newDF).isNotSameAs(nameDF);
        assertThat(newDF).isInstanceOf(LightDataFetcher.class);
    }

    @Test
    @DisplayName("additionalTypes can contain any type when building programmatically - not restricted to detached types")
    public void case3287() {
        var simpleType = newObject()
                .name("SimpleType")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var simpleInputType = newInputObject()
                .name("SimpleInput")
                .field(newInputObjectField()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var simpleInterface = GraphQLInterfaceType.newInterface()
                .name("SimpleInterface")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var simpleUnion = GraphQLUnionType.newUnionType()
                .name("SimpleUnion")
                .possibleType(simpleType)
                .build();
        var simpleEnum = GraphQLEnumType.newEnum()
                .name("SimpleEnum")
                .value("VALUE_A")
                .value("VALUE_B")
                .build();
        var simpleScalar = GraphQLScalarType.newScalar()
                .name("SimpleScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("simpleField")
                        .type(simpleType))
                .field(newFieldDefinition()
                        .name("interfaceField")
                        .type(simpleInterface))
                .field(newFieldDefinition()
                        .name("unionField")
                        .type(simpleUnion))
                .field(newFieldDefinition()
                        .name("enumField")
                        .type(simpleEnum))
                .field(newFieldDefinition()
                        .name("scalarField")
                        .type(simpleScalar))
                .field(newFieldDefinition()
                        .name("inputField")
                        .type(GraphQLString)
                        .argument(newArgument()
                                .name("input")
                                .type(simpleInputType)))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(simpleInterface, environment -> simpleType)
                .typeResolver(simpleUnion, environment -> simpleType)
                .build();
        var schema = GraphQLSchema.newSchema()
                .query(queryType)
                .codeRegistry(codeRegistry)
                .additionalType(simpleType)
                .additionalType(simpleInputType)
                .additionalType(simpleInterface)
                .additionalType(simpleUnion)
                .additionalType(simpleEnum)
                .additionalType(simpleScalar)
                .build();

        assertThat(schema).isNotNull();
        assertThat(schema.getType("SimpleType")).isEqualTo(simpleType);
        assertThat(schema.getType("SimpleInput")).isEqualTo(simpleInputType);
        assertThat(schema.getType("SimpleInterface")).isEqualTo(simpleInterface);
        assertThat(schema.getType("SimpleUnion")).isEqualTo(simpleUnion);
        assertThat(schema.getType("SimpleEnum")).isEqualTo(simpleEnum);
        assertThat(schema.getType("SimpleScalar")).isEqualTo(simpleScalar);
        assertThat(schema.getAdditionalTypes().size()).isEqualTo(6);
        assertThat(schema.getAdditionalTypes()).contains(simpleType);
        assertThat(schema.getAdditionalTypes()).contains(simpleInputType);
        assertThat(schema.getAdditionalTypes()).contains(simpleInterface);
        assertThat(schema.getAdditionalTypes()).contains(simpleUnion);
        assertThat(schema.getAdditionalTypes()).contains(simpleEnum);
        assertThat(schema.getAdditionalTypes()).contains(simpleScalar);
    }

    private static GraphQLSchema.Builder basicSchemaBuilder() {
        DataFetcher<Object> fetcher = environment -> null;
        var registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(FieldCoordinates.coordinates("QueryType", "hero"), fetcher)
                .build();
        return GraphQLSchema.newSchema()
                .codeRegistry(registry)
                .query(newObject().name("QueryType").field(newFieldDefinition().name("hero").type(GraphQLString)));
    }

    private static GraphQLDirective directive(String name, DirectiveLocation location) {
        return GraphQLDirective.newDirective().name(name).validLocation(location).build();
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }
}

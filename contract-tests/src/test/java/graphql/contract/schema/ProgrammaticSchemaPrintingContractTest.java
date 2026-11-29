package graphql.contract.schema;

import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ReverseSchemaTypeOrder;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.introspection.IntrospectionResultToSchema;
import graphql.language.Comment;
import graphql.language.DirectiveDefinition;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.IntValue;
import graphql.language.ScalarTypeDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.StringValue;
import graphql.language.TypeName;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.TypeResolver;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.idl.SchemaPrinter.Options;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLID;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.language.EnumTypeDefinition.newEnumTypeDefinition;
import static graphql.language.InputObjectTypeDefinition.newInputObjectDefinition;
import static graphql.language.InputValueDefinition.newInputValueDefinition;
import static graphql.language.InterfaceTypeDefinition.newInterfaceTypeDefinition;
import static graphql.language.ObjectTypeDefinition.newObjectTypeDefinition;
import static graphql.language.UnionTypeDefinition.newUnionTypeDefinition;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLEnumType.newEnum;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLNonNull.nonNull;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.schema.GraphQLUnionType.newUnionType;
import static graphql.schema.idl.SchemaPrinter.ExcludeGraphQLSpecifiedDirectivesPredicate;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class ProgrammaticSchemaPrintingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/programmatic-schema-printing-documents.yaml");
    private static final Options DEFAULTS = Options.defaultOptions();
    private static final Options WITHOUT_DIRECTIVES = DEFAULTS.includeDirectives(false);
    private static final TypeResolver RESOLVER = environment -> null;

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    public void printsSchemaElements(String label, ContractFixture fixture) {
        int id = fixture.integer("id");
        List<String> actual = print(id, fixture);

        if (id == 3738) {
            assertThat(actual.get(0)).isNotNull().doesNotContain("__TypeKind");
            return;
        }
        if (id == 3739) {
            assertThat(actual.get(0)).isNotNull().contains("scalar", "__TypeKind");
            return;
        }
        if (id == 3772) {
            assertThat(actual.get(0)).doesNotContain(DOCUMENTS.text("prints-schema-elements-schema"), DOCUMENTS.text("prints-schema-elements-schema-2"), DOCUMENTS.text("prints-schema-elements-schema-3"), DOCUMENTS.text("prints-schema-elements-schema-4"), DOCUMENTS.text("prints-schema-elements-schema-5"));
        }
        assertThat(actual).containsExactlyElementsOf(fixture.strings("expected"));
    }

    public static Stream<Arguments> cases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/programmatic-schema-printing.yaml").rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }

    private static List<String> print(int id, ContractFixture fixture) {
        return switch (id) {
            case 3733 -> List.of(new SchemaPrinter().print(query(field("field", nonNull(list(nonNull(list(nonNull(GraphQLInt)))))).build())));
            case 3734, 3735, 3736 -> List.of(new SchemaPrinter().print(query(field("field", GraphQLString)
                    .arguments(arguments(id)).build())));
            case 3737 -> List.of(new SchemaPrinter().print(starWarsSchema().getType("Character")));
            case 3738 -> List.of(new SchemaPrinter().print(starWarsSchema()));
            case 3739 -> List.of(new SchemaPrinter(DEFAULTS.includeIntrospectionTypes(true).includeScalarTypes(true)).print(starWarsSchema()));
            case 3743, 3744, 3745, 3746, 3747, 3748, 3749, 3750, 3751, 3752, 3753, 3754 -> List.of(printDescription(id));
            case 3756 -> List.of(printIntrospectedSchema());
            case 3772, 3773 -> List.of(printSchemaWithAdditionalScalar(id));
            case 3785 -> List.of(new SchemaPrinter(DEFAULTS.includeDirectives(ExcludeGraphQLSpecifiedDirectivesPredicate))
                    .print(schema(query(field("hello", GraphQLString).build()).transform(builder ->
                            builder.description("Hello \"\"\" \n World \"\"\" \"\"\"")))));
            case 3787 -> printProgrammaticInputValues();
            case 3788 -> List.of(printDirectiveWithPercentSign());
            case 3789 -> List.of(printReverseOrderedSchema(fixture.text("source")));
            case 3790 -> List.of(new SchemaPrinter(WITHOUT_DIRECTIVES.includeSchemaDefinition(true)).print(
                    GraphQLSchema.newSchema().query(query(field("field", GraphQLString).build())).description("About Schema").build()));
            case 3791 -> List.of(new SchemaPrinter().print(List.of(object("TestObjectA"), object("TestObjectB"))));
            case 3792 -> List.of(new SchemaPrinter(DEFAULTS.includeSchemaDefinition(true).includeAstDefinitionComments(true)).print(withAstComments()));
            case 3794 -> List.of(new SchemaPrinter(DEFAULTS.includeDirectiveDefinitions(false)).print(schema(
                    query(field("f", GraphQLString).argument(newArgument().name("arg").type(GraphQLString).defaultValue(null)).build()))));
            case 3795 -> List.of(printCustomDeprecationReasons());
            default -> throw new IllegalArgumentException("Unknown fixture " + id);
        };
    }

    private static List<GraphQLArgument> arguments(int id) {
        if (id == 3736) {
            return List.of(intArgument("arg1").description("A multiline\ncomment").build(),
                    intArgument("arg2").description("A single line comment").build());
        }
        var arg1 = intArgument("arg1").build();
        var arg2 = newArgument().name("arg2").type(GraphQLString).build();
        var arg3 = newArgument().name("arg3").type(GraphQLString)
                .defaultValueLiteral(StringValue.newStringValue("default").build()).build();
        return id == 3735 ? List.of(arg2, arg1, arg3) : List.of(arg1, arg2, arg3);
    }

    private static GraphQLArgument.Builder intArgument(String name) {
        return newArgument().name(name).type(list(nonNull(GraphQLInt)))
                .defaultValueLiteral(IntValue.newIntValue(BigInteger.TEN).build());
    }

    private static GraphQLFieldDefinition.Builder field(String name, GraphQLOutputType type) {
        return newFieldDefinition().name(name).type(type);
    }

    private static GraphQLObjectType object(String name) {
        return newObject().name(name).field(field("field", GraphQLString)).build();
    }

    private static GraphQLObjectType query(GraphQLFieldDefinition... fields) {
        return newObject().name("Query").fields(List.of(fields)).build();
    }

    private static GraphQLSchema schema(GraphQLObjectType query) {
        return GraphQLSchema.newSchema().query(query).build();
    }

    private static GraphQLScalarType scalar(String name, String description) {
        return GraphQLScalarType.newScalar().name(name).description(description).coercing(GraphQLString.getCoercing()).build();
    }

    private static GraphQLSchema starWarsSchema() {
        var wiring = RuntimeWiring.newRuntimeWiring()
                .wiringFactory(new ValidationFixtureWiring(Map.of("Asteroid", scalar("Asteroid", "desc")))).build();
        return new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(DOCUMENTS.text("star-wars-schema")), wiring);
    }

    private static String printIntrospectedSchema() {
        var response = GraphQL.newGraphQL(starWarsSchema()).build().execute(DOCUMENTS.text("standard-introspection-query"));
        assertThat(response.getErrors()).isEmpty();
        var document = new IntrospectionResultToSchema().createSchemaDefinition(response);
        return new SchemaPrinter(WITHOUT_DIRECTIVES).print(document);
    }

    private static String printDescription(int id) {
        return new SchemaPrinter(id == 3751 ? WITHOUT_DIRECTIVES.includeScalarTypes(true) : WITHOUT_DIRECTIVES)
                .print(schemaForDescription(id));
    }

    private static GraphQLSchema schemaForDescription(int id) {
        return switch (id) {
            case 3743 -> schema(object("Query").transform(builder -> builder.description("About Query\nSecond Line")));
            case 3744 -> schema(query(field("field", GraphQLString).description("About field\nsecond").build()));
            case 3745 -> schema(query(field("field", GraphQLString).description("").build()));
            case 3746 -> schema(query(field("field", newEnum().name("Enum").description("About enum")
                    .value("value", "value", "value desc").build()).build()));
            case 3747 -> unionSchema(true);
            case 3748 -> unionSchema(false);
            case 3749 -> inputDescriptionSchema();
            case 3750 -> interfaceDescriptionSchema();
            case 3751 -> schema(query(field("field", scalar("Scalar", "about scalar")).build()));
            case 3752 -> argumentDescriptionSchema();
            case 3753 -> schemaWithSeveralTypes();
            case 3754 -> schema(query(field("field", GraphQLString).description("\n").build()).transform(builder -> builder.description("test")));
            default -> throw new IllegalArgumentException("Unknown fixture " + id);
        };
    }

    private static GraphQLSchema unionSchema(boolean describe) {
        var union = describe ? newUnionType().name("Union").description("About union").possibleType(object("PossibleType")).build()
                : newUnionType().name("Union").possibleTypes(object("PossibleType1"), object("PossibleType2")).build();
        return GraphQLSchema.newSchema().query(query(field("field", union).build()))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().typeResolver(union, RESOLVER).build()).build();
    }

    private static GraphQLSchema inputDescriptionSchema() {
        var input = newInputObject().name("Input").description("About input")
                .field(newInputObjectField().name("field").description("about field").type(GraphQLString)).build();
        return schema(query(field("field", GraphQLString).argument(newArgument().name("arg").type(input)).build()));
    }

    private static GraphQLSchema interfaceDescriptionSchema() {
        var iface = newInterface().name("Interface").description("about interface")
                .field(field("field", GraphQLString).description("about field")).build();
        return GraphQLSchema.newSchema().query(query(field("field", iface).build()))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().typeResolver(iface, RESOLVER).build()).build();
    }

    private static GraphQLSchema argumentDescriptionSchema() {
        return schema(query(field("field", GraphQLString)
                .argument(newArgument().name("arg1").description("about arg1").type(GraphQLString))
                .argument(newArgument().name("arg2").type(GraphQLString))
                .argument(newArgument().name("arg3").description("about 3\nsecond line").type(GraphQLString)).build()));
    }

    private static GraphQLSchema schemaWithSeveralTypes() {
        var input = newInputObject().name("inputObjectType").field(newInputObjectField().name("field").type(GraphQLString)).build();
        var iface = newInterface().name("interfaceType").field(field("field", GraphQLString)).build();
        var withInterface = object("objectWithInterface").transform(builder -> builder.withInterface(iface));
        var enumType = newEnum().name("enumType").value("GraphQLEnumValueDefinition").build();
        var query = query(field("field1", object("objectType")).argument(newArgument().name("arg").type(input)).build(),
                field("field2", withInterface).build(), field("field3", enumType).build());
        return GraphQLSchema.newSchema().query(query).codeRegistry(GraphQLCodeRegistry.newCodeRegistry().typeResolver(iface, RESOLVER).build()).build();
    }

    private static String printSchemaWithAdditionalScalar(int id) {
        var scalar = scalar(id == 3772 ? "RandomScalar" : "Scalar", "about scalar");
        var field = id == 3772 ? field("scalarType", scalar) : field("someType", GraphQLInt);
        var schema = GraphQLSchema.newSchema().query(query(field.build())).additionalType(scalar).build();
        return new SchemaPrinter(id == 3772 ? WITHOUT_DIRECTIVES : WITHOUT_DIRECTIVES.includeScalarTypes(true)).print(schema);
    }

    private static List<String> printProgrammaticInputValues() {
        var type = newInputObject().name("Compound").field(newInputObjectField().name("a").type(GraphQLString))
                .field(newInputObjectField().name("b").type(GraphQLString)).build();
        var input = Map.of("a", "A", "b", "B");
        var arg = newArgument().name("arg").type(type).defaultValueProgrammatic(input);
        var directive = GraphQLAppliedDirective.newDirective().name("foo")
                .argument(argument -> argument.name("arg").type(type).valueProgrammatic(input)).build();
        var printer = new SchemaPrinter();
        return List.of(printer.print(newObject().name("obj").field(field("f", GraphQLString).argument(arg)).build()),
                printer.print(newObject().name("obj").field(field("f", GraphQLString).withAppliedDirective(directive)).build()));
    }

    private static String printDirectiveWithPercentSign() {
        var directive = GraphQLAppliedDirective.newDirective().name("constraint")
                .argument(argument -> argument.name("regex").type(GraphQLString).valueProgrammatic("%")).build();
        var input = newInputObject().name("Person").field(newInputObjectField().name("thisMustBeAPercentageSign")
                .type(GraphQLString).withAppliedDirective(directive)).build();
        return new SchemaPrinter().print(input);
    }

    private static String printReverseOrderedSchema(String sdl) {
        var scalars = Map.of("XScalar", scalar("XScalar", null), "YScalar", scalar("YScalar", null),
                "ZScalar", scalar("ZScalar", null));
        var wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring(scalars)).build();
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring);
        return new SchemaPrinter(DEFAULTS.setComparators(new ReverseSchemaTypeOrder())).print(schema);
    }

    private static String printCustomDeprecationReasons() {
        var enumType = newEnum().name("Enum").value(GraphQLEnumValueDefinition.newEnumValueDefinition()
                .name("DEPRECATED_WITH_REASON").deprecationReason("Custom enum value reason").build()).build();
        var output = newObject().name("Field").field(field("deprecatedWithReason", enumType).deprecate("Custom field reason")).build();
        var input = newInputObject().name("Input").field(newInputObjectField().name("deprecatedWithReason")
                .type(enumType).deprecate("Custom input reason")).build();
        var query = query(field("field", output).argument(newArgument().name("deprecatedWithReason")
                .type(input).deprecate("Custom argument reason")).build());
        return new SchemaPrinter(DEFAULTS.includeDirectiveDefinitions(false).includeDirectives(name -> true)).print(schema(query));
    }

    private static GraphQLSchema withAstComments() {
        var exampleDirective = GraphQLDirective.newDirective().name("example").validLocation(DirectiveLocation.ENUM_VALUE)
                .description(" custom directive 'example' description 1")
                .definition(DirectiveDefinition.newDirectiveDefinition().comments(makeComments(" custom directive 'example' comment 1")).build()).build();
        var asteroidType = GraphQLScalarType.newScalar().name("Asteroid").description("desc")
                .definition(ScalarTypeDefinition.newScalarTypeDefinition().name("Asteroid").comments(makeComments(DOCUMENTS.text("with-ast-comments-schema"))).build())
                .coercing(GraphQLString.getCoercing())
                .build();
        var nodeType = newInterface().name("Node")
                .field(newFieldDefinition().name("id").type(nonNull(GraphQLID)).build())
                .build();
        var planetType = newObject().name("Planet")
                .field(newFieldDefinition().name("hitBy").type(asteroidType).build())
                .field(newFieldDefinition().name("name").type(GraphQLString).build())
                .build();
        var episodeType = newEnum().name("Episode")
                .definition(newEnumTypeDefinition().name("Episode").comments(
                        makeComments(" enum Episode comment 1", " enum Episode comment 2")).build())
                .values(List.of(
                        GraphQLEnumValueDefinition.newEnumValueDefinition().name("EMPIRE")
                                .definition(EnumValueDefinition.newEnumValueDefinition().name("EMPIRE").comments(makeComments(" enum value EMPIRE comment 1")).build()).build(),
                        GraphQLEnumValueDefinition.newEnumValueDefinition().name("JEDI").build(),
                        GraphQLEnumValueDefinition.newEnumValueDefinition().name("NEWHOPE").withDirective(exampleDirective).build()))
                .build();
        var characterType = newInterface().name("Character").withInterface(nodeType)
                .definition(newInterfaceTypeDefinition().comments(
                        makeComments(" interface Character comment 1", " interface Character comment 2")).build())
                .field(newFieldDefinition().name("appearsIn").type(list(episodeType)).build())
                .field(newFieldDefinition().name("friends").type(list(typeRef("Character"))).build())
                .field(newFieldDefinition().name("id").type(nonNull(GraphQLID)).build())
                .field(newFieldDefinition().name("name").type(GraphQLString).build())
                .build();
        var droidType = newObject().name("Droid").withInterfaces(characterType, nodeType)
                .field(newFieldDefinition().name("appearsIn").type(nonNull(list(episodeType))).build())
                .field(newFieldDefinition().name("friends").type(list(typeRef("Character"))).build())
                .field(newFieldDefinition().name("id").type(nonNull(GraphQLID)).build())
                .field(newFieldDefinition().name("madeOn").type(planetType).build())
                .field(newFieldDefinition().name("name").type(nonNull(GraphQLString)).build())
                .field(newFieldDefinition().name("primaryFunction").type(GraphQLString).build())
                .build();
        var humanType = newObject().name("Human").withInterfaces(characterType, nodeType)
                .field(newFieldDefinition().name("appearsIn").type(nonNull(list(episodeType))).build())
                .field(newFieldDefinition().name("friends").type(list(typeRef("Character"))).build())
                .field(newFieldDefinition().name("homePlanet").type(GraphQLString).build())
                .field(newFieldDefinition().name("id").type(nonNull(GraphQLID)).build())
                .field(newFieldDefinition().name("name").type(nonNull(GraphQLString)).build())
                .build();
        var humanoidType = newUnionType().name("Humanoid")
                .definition(newUnionTypeDefinition().comments(makeComments(" union type Humanoid comment 1")).build())
                .possibleTypes(humanType, droidType)
                .build();
        var queryType = newObject().name("Query")
                .definition(newObjectTypeDefinition().comments(makeComments(" type query comment 1", " type query comment 2")).build())
                .field(newFieldDefinition().name("hero").type(characterType)
                        .definition(FieldDefinition.newFieldDefinition().name("hero").type(new TypeName("Character")).comments(makeComments(" query field 'hero' comment")).build())
                        .argument(newArgument().name("episode").type(episodeType).build())
                        .build())
                .field(newFieldDefinition().name("humanoid").type(humanoidType)
                        .definition(FieldDefinition.newFieldDefinition().name("humanoid").type(new TypeName("Humanoid")).comments(makeComments(" query field 'humanoid' comment")).build())
                        .argument(newArgument().name("id").type(nonNull(GraphQLID)).build())
                        .build())
                .build();
        var gunType = newInputObject().name("Gun")
                .definition(newInputObjectDefinition().comments(makeComments(" input type Gun comment 1")).build())
                .field(newInputObjectField().name("name").type(GraphQLString)
                        .definition(newInputValueDefinition().comments(makeComments(" gun 'name' input value comment")).build()).build())
                .field(newInputObjectField().name("caliber").type(GraphQLInt)
                        .definition(newInputValueDefinition().comments(makeComments(" gun 'caliber' input value comment")).build()).build())
                .build();
        var schema = GraphQLSchema.newSchema()
                .additionalDirective(exampleDirective)
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry()
                        .typeResolver(characterType, RESOLVER)
                        .typeResolver(humanoidType, RESOLVER)
                        .typeResolver(nodeType, RESOLVER)
                        .build())
                .definition(SchemaDefinition.newSchemaDefinition().comments(
                        makeComments("schema comment 1", "       schema comment 2 with leading spaces")).build())
                .mutation(newObject().name("Mutation")
                        .field(newFieldDefinition().name("shoot").type(queryType).arguments(List.of(
                                newArgument().name("id").type(nonNull(GraphQLString))
                                        .definition(newInputValueDefinition().comments(makeComments(" arg 'id'")).build()).build(),
                                newArgument().name("with").type(gunType)
                                        .definition(newInputValueDefinition().comments(makeComments(" arg 'with'")).build()).build()))
                                .build())
                        .build())
                .query(queryType)
                .build();
        return schema;
    }

    private static List<Comment> makeComments(String... comments) {
        return Arrays.stream(comments).map(comment -> new Comment(comment, null)).toList();
    }
}

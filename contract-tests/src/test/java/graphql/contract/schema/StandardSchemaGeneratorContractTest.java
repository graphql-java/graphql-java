package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.JsonFixtureCoercing;
import graphql.contract.helper.ScalarAstFixtureWiring;
import graphql.introspection.Introspection;
import graphql.language.Node;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLDirectiveContainer;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.GraphqlTypeComparatorRegistry;
import graphql.schema.idl.MockedWiringFactory;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.visibility.BlockedFields;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLFloat;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.language.AstPrinter.printAst;
import static graphql.schema.idl.SchemaGenerator.Options.defaultOptions;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class StandardSchemaGeneratorContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/standard-schema-generator-documents.yaml");
    private static final String OBJECT_DIRECTIVES = DOCUMENTS.text("object-directives");

    private static final String TYPE_DIRECTIVES = DOCUMENTS.text("type-directives");

    private static final String SCALAR_AST = DOCUMENTS.text("scalar-ast");

    @Test
    @DisplayName("test simple schema generate")
    public void case3588() {
        var schemaSpec = DOCUMENTS.text("case3588-schema");
        var schema = schema(schemaSpec);

        commonSchemaAsserts(schema);
    }

    @Test
    @DisplayName("schema can come from multiple sources and be bound together")
    public void case3589() {
        var schemaSpec1 = DOCUMENTS.text("case3589-schema");
        var schemaSpec2 = DOCUMENTS.text("case3589-schema-2");
        var schemaSpec3 = DOCUMENTS.text("case3589-schema-3");
        var typeRegistry1 = new SchemaParser().parse(schemaSpec1);
        var typeRegistry2 = new SchemaParser().parse(schemaSpec2);
        var typeRegistry3 = new SchemaParser().parse(schemaSpec3);
        typeRegistry1.merge(typeRegistry2).merge(typeRegistry3);
        var schema = new SchemaGenerator().makeExecutableSchema(typeRegistry1, RuntimeWiring.newRuntimeWiring().build());

        commonSchemaAsserts(schema);
    }

    @Test
    @DisplayName("union type: union members only used once")
    public void case3591() {
        var spec = DOCUMENTS.text("case3591-schema");
        var schema = schema(spec);

        var foobar = schema.getQueryType().getFieldDefinition("foobar");
        assertThat(foobar.getType()).isInstanceOf(GraphQLUnionType.class);
        var types = ((GraphQLUnionType) foobar.getType()).getTypes();
        assertThat(types.size()).isEqualTo(2);
        assertThat(types.get(0)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(1)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(0).getName()).isEqualTo("Bar");
        assertThat(types.get(1).getName()).isEqualTo("Foo");
    }

    @Test
    @DisplayName("union type: union declared before members")
    public void case3592() {
        var spec = DOCUMENTS.text("case3592-schema");
        var schema = schema(spec);

        var foobar = schema.getQueryType().getFieldDefinition("foobar");
        assertThat(foobar.getType()).isInstanceOf(GraphQLUnionType.class);
        var types = ((GraphQLUnionType) foobar.getType()).getTypes();
        assertThat(types.size()).isEqualTo(2);
        assertThat(types.get(0)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(1)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(0).getName()).isEqualTo("Bar");
        assertThat(types.get(1).getName()).isEqualTo("Foo");
    }

    @Test
    @DisplayName("union type: recursive definition via union type: Foo -> FooOrBar -> Foo  ")
    public void case3593() {
        var spec = DOCUMENTS.text("case3593-schema");
        var schema = schema(spec);

        var foobar = schema.getQueryType().getFieldDefinition("foobar");
        assertThat(foobar.getType()).isInstanceOf(GraphQLUnionType.class);
        var unionType = GraphQLUnionType.class.cast(foobar.getType());
        assertThat(unionType.getName()).isEqualTo("FooOrBar");
        assertThat(unionType.getDefinition().getName()).isEqualTo("FooOrBar");
        var types = unionType.getTypes();
        assertThat(types.size()).isEqualTo(2);
        assertThat(types.get(0)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(1)).isInstanceOf(GraphQLObjectType.class);
        assertThat(types.get(0).getName()).isEqualTo("Bar");
        assertThat(types.get(1).getName()).isEqualTo("Foo");
    }

    @Test
    @DisplayName("enum types are handled")
    public void case3594() {
        var spec = DOCUMENTS.text("case3594-schema");
        var schema = schema(spec);

        var rgbField = schema.getQueryType().getFieldDefinition("rgb");
        assertThat(rgbField.getType()).isInstanceOf(GraphQLEnumType.class);
        var enumType = GraphQLEnumType.class.cast(rgbField.getType());
        assertThat(enumType.getName()).isEqualTo("RGB");
        assertThat(enumType.getDefinition().getName()).isEqualTo("RGB");
        assertThat(enumType.getValues().get(0).getValue()).isEqualTo("BLUE");
        assertThat(enumType.getValues().get(1).getValue()).isEqualTo("GREEN");
        assertThat(enumType.getValues().get(2).getValue()).isEqualTo("RED");
    }

    @Test
    @DisplayName("interface types are handled")
    public void case3595() {
        var spec = DOCUMENTS.text("case3595-schema");
        var schema = schema(spec);

        var interfaceType = GraphQLInterfaceType.class.cast(schema.getQueryType().getInterfaces().get(0));
        assertThat(interfaceType.getName()).isEqualTo("Foo");
        assertThat(interfaceType.getDefinition().getName()).isEqualTo("Foo");
        assertThat(schema.getQueryType().getFieldDefinitions().get(0).getName()).isEqualTo("is_bar");
        assertThat(GraphQLTypeUtil.simplePrint(schema.getQueryType().getFieldDefinitions().get(0).getType())).isEqualTo("Boolean");
        assertThat(schema.getQueryType().getFieldDefinitions().get(1).getName()).isEqualTo("is_foo");
        assertThat(GraphQLTypeUtil.simplePrint(schema.getQueryType().getFieldDefinitions().get(1).getType())).isEqualTo("Boolean");
    }

    @Test
    @DisplayName("type extensions can be specified multiple times #406")
    public void case3596() {
        var spec = DOCUMENTS.text("case3596-schema");
        var schema = schema(spec);

        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("BaseType"));
        assertThat(type.getFieldDefinitions().size()).isEqualTo(6);
        assertThat(type.getFieldDefinitions().get(0).getName()).isEqualTo("baseField");
        assertThat(GraphQLTypeUtil.simplePrint(type.getFieldDefinitions().get(0).getType())).isEqualTo("String");
        assertThat(type.getFieldDefinitions().get(1).getName()).isEqualTo("extraField1");
        assertThat(GraphQLTypeUtil.simplePrint(type.getFieldDefinitions().get(1).getType())).isEqualTo("String");
        assertThat(type.getFieldDefinitions().get(2).getName()).isEqualTo("extraField2");
        assertThat(GraphQLTypeUtil.simplePrint(type.getFieldDefinitions().get(2).getType())).isEqualTo("Int");
        assertThat(type.getFieldDefinitions().get(3).getName()).isEqualTo("extraField3");
        assertThat(GraphQLTypeUtil.simplePrint(type.getFieldDefinitions().get(3).getType())).isEqualTo("ID");
        assertThat(type.getFieldDefinitions().get(4).getName()).isEqualTo("extraField4");
        assertThat(GraphQLTypeUtil.simplePrint(type.getFieldDefinitions().get(4).getType())).isEqualTo("Boolean");
        assertThat(type.getFieldDefinitions().get(5).getName()).isEqualTo("extraField5");
        assertThat(type.getFieldDefinitions().get(5).getType()).isInstanceOf(GraphQLNonNull.class);
        var interfaces = type.getInterfaces();
        assertThat(interfaces.size()).isEqualTo(3);
        assertThat(interfaces.get(0).getName()).isEqualTo("Interface1");
        assertThat(interfaces.get(1).getName()).isEqualTo("Interface2");
        assertThat(interfaces.get(2).getName()).isEqualTo("Interface3");
    }

    @Test
    @DisplayName("read me type example makes sense")
    public void case3597() {
        var spec = DOCUMENTS.text("case3597-schema");
        var schema = schema(spec);

        GraphQLObjectType type = schema.getQueryType();
        assertThat(type.getName()).isEqualTo("Human");
        assertThat(type.getFieldDefinitions().get(0).getName()).isEqualTo("appearsIn");
        assertThat(type.getFieldDefinitions().get(1).getName()).isEqualTo("friends");
        assertThat(type.getFieldDefinitions().get(2).getName()).isEqualTo("homePlanet");
        assertThat(type.getFieldDefinitions().get(3).getName()).isEqualTo("id");
        assertThat(type.getFieldDefinitions().get(4).getName()).isEqualTo("name");
        assertThat(type.getInterfaces().size()).isEqualTo(1);
        assertThat(type.getInterfaces().get(0).getName()).isEqualTo("Character");
    }

    @Test
    @DisplayName("schema with subscription")
    public void case3600() {
        var spec = DOCUMENTS.text("case3600-schema");
        var schema = schema(spec);

        assertThat(schema.getSubscriptionType().getName()).isEqualTo("Subscription");
    }

    @Test
    @DisplayName("comments are used as descriptions")
    public void case3601() {
        var spec = DOCUMENTS.text("case3601-schema");
        var schema = schema(spec);

        assertThat(schema.getQueryType().getDescription()).isEqualTo("description 1\n description 2");
        assertThat(schema.getQueryType().getFieldDefinition("foo").getDescription()).isEqualTo(" description 3");
        assertThat(GraphQLUnionType.class.cast(schema.getType("Union")).getDescription()).isEqualTo(" description 4");
        assertThat(GraphQLInterfaceType.class.cast(schema.getType("Interface")).getDescription()).isEqualTo(" description 5");
        assertThat(GraphQLInterfaceType.class.cast(schema.getType("Interface")).getFieldDefinition("foo").getDescription()).isEqualTo(DOCUMENTS.text("case3601-schema-2"));
        assertThat(GraphQLInputObjectType.class.cast(schema.getType("Input")).getDescription()).isEqualTo(" description 6 ");
        assertThat(GraphQLInputObjectType.class.cast(schema.getType("Input")).getFieldDefinition("foo").getDescription()).isEqualTo(DOCUMENTS.text("case3601-schema-3"));
        assertThat(GraphQLEnumType.class.cast(schema.getType("Enum")).getDescription()).isEqualTo(" description 7");
        assertThat(GraphQLEnumType.class.cast(schema.getType("Enum")).getValue("FOO").getDescription()).isEqualTo(DOCUMENTS.text("case3601-schema-4"));
    }

    @Test
    @DisplayName("doc string comments are used as descriptions by preference")
    public void case3602() {
        var spec = DOCUMENTS.text("case3602-schema");
        var schema = schema(spec);

        assertThat(schema.getQueryType().getDescription()).isEqualTo("docstring 1");
        assertThat(schema.getQueryType().getFieldDefinition("foo").getDescription()).isEqualTo("docstring 3");
        assertThat(GraphQLUnionType.class.cast(schema.getType("Union")).getDescription()).isEqualTo("docstring 4");
        assertThat(GraphQLInterfaceType.class.cast(schema.getType("Interface")).getDescription()).isEqualTo("docstring 5");
        assertThat(GraphQLInterfaceType.class.cast(schema.getType("Interface")).getFieldDefinition("foo").getDescription()).isEqualTo("docstring interface field");
        assertThat(GraphQLInputObjectType.class.cast(schema.getType("Input")).getDescription()).isEqualTo("docstring 6");
        assertThat(GraphQLInputObjectType.class.cast(schema.getType("Input")).getFieldDefinition("foo").getDescription()).isEqualTo("docstring input field");
        assertThat(GraphQLEnumType.class.cast(schema.getType("Enum")).getDescription()).isEqualTo("docstring 7");
        assertThat(GraphQLEnumType.class.cast(schema.getType("Enum")).getValue("FOO").getDescription()).isEqualTo("docstring enum value");
    }

    @Test
    @DisplayName("comments are separated from descriptions with empty lines")
    public void case3603() {
        var spec = DOCUMENTS.text("case3603-schema");
        var schema = schema(spec);

        assertThat(schema.getQueryType().getDescription()).isEqualTo(" description 1\n description 2");
        assertThat(schema.getQueryType().getFieldDefinition("foo").getDescription()).isEqualTo(" description 3\n description 4");
    }

    @Test
    @DisplayName("deprecated directive is supported")
    public void case3607() {
        var spec = DOCUMENTS.text("case3607-schema");
        var schema = schema(spec);
        GraphQLEnumType enumType = GraphQLEnumType.class.cast(schema.getType("Enum"));
        GraphQLObjectType queryType = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(enumType.getValue("foo").getDeprecationReason()).isEqualTo("foo reason");
        assertThat(enumType.getValue("bar").getDeprecationReason()).isEqualTo("No longer supported");
        assertThat(enumType.getValue("baz").isDeprecated()).isFalse();
        assertThat(queryType.getFieldDefinition("foo").getDeprecationReason()).isEqualTo("foo reason");
        assertThat(queryType.getFieldDefinition("bar").getDeprecationReason()).isEqualTo("No longer supported");
        assertThat(queryType.getFieldDefinition("baz").isDeprecated()).isFalse();
    }

    @Test
    @DisplayName("specifiedBy directive is supported")
    public void case3608() {
        var spec = DOCUMENTS.text("case3608-schema");
        var schema = schema(spec);
        GraphQLScalarType scalar = GraphQLScalarType.class.cast(schema.getType("MyScalar"));

        assertThat(scalar.getSpecifiedByUrl()).isEqualTo("myUrl.example");
        assertThat(scalar.getDescription()).isEqualTo("My scalar has a specifiedBy url");
    }

    @Test
    @DisplayName("specifiedBy can be added via extension")
    public void case3610() {
        var spec = DOCUMENTS.text("case3610-schema");
        var schema = schema(spec);
        GraphQLScalarType scalar = GraphQLScalarType.class.cast(schema.getType("MyScalar"));

        assertThat(scalar.getSpecifiedByUrl()).isEqualTo("myUrl.example");
    }

    @Test
    @DisplayName("schema is optional if there is a type called Query")
    public void case3611() {
        var spec = DOCUMENTS.text("case3611-schema");
        var schema = schema(spec);

        assertThat(schema).isNotNull();
        assertThat(schema.getQueryType()).isNotNull();
        assertThat(schema.getMutationType()).isNull();
        assertThat(schema.getSubscriptionType()).isNull();
        assertThat(schema.getQueryType().getFieldDefinition("field").getType()).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("schema is optional if there is a type called Query while Mutation and Subscription will be found")
    public void case3612() {
        var spec = DOCUMENTS.text("case3612-schema");
        var schema = schema(spec);

        assertThat(schema).isNotNull();
        assertThat(schema.getQueryType()).isNotNull();
        assertThat(schema.getMutationType()).isNotNull();
        assertThat(schema.getSubscriptionType()).isNotNull();
        assertThat(schema.getQueryType().getFieldDefinition("field").getType()).isEqualTo(GraphQLString);
        assertThat(schema.getMutationType().getFieldDefinition("field").getType()).isEqualTo(GraphQLInt);
        assertThat(schema.getSubscriptionType().getFieldDefinition("field").getType()).isEqualTo(GraphQLBoolean);
    }

    @Test
    @DisplayName("builds additional types not referenced from schema top level")
    public void case3613() {
        var spec = DOCUMENTS.text("case3613-schema");
        var schema = schema(spec);

        assertThat(schema.getType("ReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("ReferencedB")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedB")).isInstanceOf(GraphQLInputObjectType.class);
        assertThat(schema.getType("UnReferencedC")).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(schema.getType("UnReferencedD")).isInstanceOf(GraphQLUnionType.class);
    }

    @Test
    @DisplayName("nested additional types should be part of the additional types, not the schema types")
    public void case3614() {
        var spec = DOCUMENTS.text("case3614-schema");
        var schema = schema(spec);

        assertThat(schema.getType("ReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedB")).isInstanceOf(GraphQLInputObjectType.class);
        assertThat(schema.getType("UnReferencedC")).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(schema.getType("UnReferencedD")).isInstanceOf(GraphQLUnionType.class);
        assertThat(schema.getType("UnReferencedNestedE")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedNestedF")).isInstanceOf(GraphQLInputObjectType.class);
        var namedTypes = schema.getAdditionalTypes();
        assertThat(namedTypes.stream().map(GraphQLNamedType.class::cast).map(GraphQLNamedType::getName).collect(Collectors.toSet())).isEqualTo(Set.copyOf(List.of("UnReferencedA",
                                    "UnReferencedB",
                                    "UnReferencedC",
                                    "UnReferencedD",
                                    "UnReferencedNestedE",
                                    "UnReferencedNestedF",
                                    "UnReferencedScalarA",
                                    "UnReferencedScalarB")));
    }

    @Test
    @DisplayName("nested additional types recursive")
    public void case3615() {
        var spec = DOCUMENTS.text("case3615-schema");
        var schema = schema(spec);

        assertThat(schema.getType("ReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedA")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("UnReferencedNestedB")).isInstanceOf(GraphQLObjectType.class);
        var namedTypes = schema.getAdditionalTypes();
        assertThat(namedTypes.stream().map(GraphQLNamedType.class::cast).map(GraphQLNamedType::getName).collect(Collectors.toSet())).isEqualTo(Set.copyOf(List.of("UnReferencedA", "UnReferencedNestedB")));
    }

    @Test
    @DisplayName("object type directives are gathered and turned into runtime objects with arguments")
    public void case3618() {
        var spec = OBJECT_DIRECTIVES;
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(type.getDirectives().size()).isEqualTo(4);
        assertThat(type.getDirectives().get(0).getName()).isEqualTo("directive1");
        assertThat(type.getDirectives().get(0).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(1).getName()).isEqualTo("directive2");
        assertThat(type.getDirectives().get(1).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(2).getName()).isEqualTo("directive3");
        assertThat(type.getDirectives().get(2).getDefinition()).isNotNull();
        var field1 = type.getFieldDefinition("field1");
        assertThat(field1.getDirectives().size()).isEqualTo(1);
        var fieldDirective1 = field1.getDirectives().get(0);
        assertThat(fieldDirective1.getName()).isEqualTo("fieldDirective1");
        var field2 = type.getFieldDefinition("field2");
        assertThat(field2.getDirectives().size()).isEqualTo(1);
        var fieldDirective2 = field2.getDirectives().get(0);
        assertThat(fieldDirective2.getName()).isEqualTo("fieldDirective2");
        var directive = GraphQLAppliedDirective.class.cast(type.getAppliedDirectives().get(3));
        assertThat(directive.getName()).isEqualTo("directiveWithArgs");
        assertThat(directive.getArguments().size()).isEqualTo(5);
        assertThat(directive.getArguments().get(0).getName()).isEqualTo("boolArg");
        assertThat(directive.getArguments().get(0).getType()).isEqualTo(GraphQLBoolean);
        assertThat(printAst(Node.class.cast(directive.getArguments().get(0).getArgumentValue().getValue()))).isEqualTo("true");
    }

    @Test
    @DisplayName("object type directives are gathered and turned into runtime objects with arguments")
    public void case3619() {
        var spec = OBJECT_DIRECTIVES;
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(type.getDirectives().size()).isEqualTo(4);
        assertThat(type.getDirectives().get(0).getName()).isEqualTo("directive1");
        assertThat(type.getDirectives().get(0).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(1).getName()).isEqualTo("directive2");
        assertThat(type.getDirectives().get(1).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(2).getName()).isEqualTo("directive3");
        assertThat(type.getDirectives().get(2).getDefinition()).isNotNull();
        var field1 = type.getFieldDefinition("field1");
        assertThat(field1.getDirectives().size()).isEqualTo(1);
        var fieldDirective1 = field1.getDirectives().get(0);
        assertThat(fieldDirective1.getName()).isEqualTo("fieldDirective1");
        var field2 = type.getFieldDefinition("field2");
        assertThat(field2.getDirectives().size()).isEqualTo(1);
        var fieldDirective2 = field2.getDirectives().get(0);
        assertThat(fieldDirective2.getName()).isEqualTo("fieldDirective2");
        var directive = GraphQLAppliedDirective.class.cast(type.getAppliedDirectives().get(3));
        assertThat(directive.getName()).isEqualTo("directiveWithArgs");
        assertThat(directive.getArguments().size()).isEqualTo(5);
        assertThat(directive.getArguments().get(1).getName()).isEqualTo("floatArg");
        assertThat(directive.getArguments().get(1).getType()).isEqualTo(GraphQLFloat);
        assertThat(printAst(Node.class.cast(directive.getArguments().get(1).getArgumentValue().getValue()))).isEqualTo("1.1");
    }

    @Test
    @DisplayName("object type directives are gathered and turned into runtime objects with arguments")
    public void case3620() {
        var spec = OBJECT_DIRECTIVES;
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(type.getDirectives().size()).isEqualTo(4);
        assertThat(type.getDirectives().get(0).getName()).isEqualTo("directive1");
        assertThat(type.getDirectives().get(0).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(1).getName()).isEqualTo("directive2");
        assertThat(type.getDirectives().get(1).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(2).getName()).isEqualTo("directive3");
        assertThat(type.getDirectives().get(2).getDefinition()).isNotNull();
        var field1 = type.getFieldDefinition("field1");
        assertThat(field1.getDirectives().size()).isEqualTo(1);
        var fieldDirective1 = field1.getDirectives().get(0);
        assertThat(fieldDirective1.getName()).isEqualTo("fieldDirective1");
        var field2 = type.getFieldDefinition("field2");
        assertThat(field2.getDirectives().size()).isEqualTo(1);
        var fieldDirective2 = field2.getDirectives().get(0);
        assertThat(fieldDirective2.getName()).isEqualTo("fieldDirective2");
        var directive = GraphQLAppliedDirective.class.cast(type.getAppliedDirectives().get(3));
        assertThat(directive.getName()).isEqualTo("directiveWithArgs");
        assertThat(directive.getArguments().size()).isEqualTo(5);
        assertThat(directive.getArguments().get(2).getName()).isEqualTo("intArg");
        assertThat(directive.getArguments().get(2).getType()).isEqualTo(GraphQLInt);
        assertThat(printAst(Node.class.cast(directive.getArguments().get(2).getArgumentValue().getValue()))).isEqualTo("1");
    }

    @Test
    @DisplayName("object type directives are gathered and turned into runtime objects with arguments")
    public void case3621() {
        var spec = OBJECT_DIRECTIVES;
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(type.getDirectives().size()).isEqualTo(4);
        assertThat(type.getDirectives().get(0).getName()).isEqualTo("directive1");
        assertThat(type.getDirectives().get(0).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(1).getName()).isEqualTo("directive2");
        assertThat(type.getDirectives().get(1).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(2).getName()).isEqualTo("directive3");
        assertThat(type.getDirectives().get(2).getDefinition()).isNotNull();
        var field1 = type.getFieldDefinition("field1");
        assertThat(field1.getDirectives().size()).isEqualTo(1);
        var fieldDirective1 = field1.getDirectives().get(0);
        assertThat(fieldDirective1.getName()).isEqualTo("fieldDirective1");
        var field2 = type.getFieldDefinition("field2");
        assertThat(field2.getDirectives().size()).isEqualTo(1);
        var fieldDirective2 = field2.getDirectives().get(0);
        assertThat(fieldDirective2.getName()).isEqualTo("fieldDirective2");
        var directive = GraphQLAppliedDirective.class.cast(type.getAppliedDirectives().get(3));
        assertThat(directive.getName()).isEqualTo("directiveWithArgs");
        assertThat(directive.getArguments().size()).isEqualTo(5);
        assertThat(directive.getArguments().get(3).getName()).isEqualTo("nullArg");
        assertThat(directive.getArguments().get(3).getType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(directive.getArguments().get(3).getArgumentValue().getValue()))).isEqualTo("null");
    }

    @Test
    @DisplayName("object type directives are gathered and turned into runtime objects with arguments")
    public void case3622() {
        var spec = OBJECT_DIRECTIVES;
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(type.getDirectives().size()).isEqualTo(4);
        assertThat(type.getDirectives().get(0).getName()).isEqualTo("directive1");
        assertThat(type.getDirectives().get(0).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(1).getName()).isEqualTo("directive2");
        assertThat(type.getDirectives().get(1).getDefinition()).isNotNull();
        assertThat(type.getDirectives().get(2).getName()).isEqualTo("directive3");
        assertThat(type.getDirectives().get(2).getDefinition()).isNotNull();
        var field1 = type.getFieldDefinition("field1");
        assertThat(field1.getDirectives().size()).isEqualTo(1);
        var fieldDirective1 = field1.getDirectives().get(0);
        assertThat(fieldDirective1.getName()).isEqualTo("fieldDirective1");
        var field2 = type.getFieldDefinition("field2");
        assertThat(field2.getDirectives().size()).isEqualTo(1);
        var fieldDirective2 = field2.getDirectives().get(0);
        assertThat(fieldDirective2.getName()).isEqualTo("fieldDirective2");
        var directive = GraphQLAppliedDirective.class.cast(type.getAppliedDirectives().get(3));
        assertThat(directive.getName()).isEqualTo("directiveWithArgs");
        assertThat(directive.getArguments().size()).isEqualTo(5);
        assertThat(directive.getArguments().get(4).getName()).isEqualTo("strArg");
        assertThat(directive.getArguments().get(4).getType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(directive.getArguments().get(4).getArgumentValue().getValue()))).isEqualTo("\"String\"");
    }

    @Test
    @DisplayName("other type directives are captured")
    public void case3623() {
        var spec = TYPE_DIRECTIVES;
        var schema = schema(spec);
        GraphQLDirectiveContainer container = GraphQLDirectiveContainer.class.cast(schema.getType("IFace"));

        assertThat(container.getAppliedDirective("IFaceDirective")).isNotNull();
    }

    @Test
    @DisplayName("other type directives are captured")
    public void case3624() {
        var spec = TYPE_DIRECTIVES;
        var schema = schema(spec);
        GraphQLDirectiveContainer container = GraphQLDirectiveContainer.class.cast(schema.getType("Onion"));

        assertThat(container.getAppliedDirective("OnionDirective")).isNotNull();
    }

    @Test
    @DisplayName("other type directives are captured")
    public void case3625() {
        var spec = TYPE_DIRECTIVES;
        var schema = schema(spec);
        GraphQLDirectiveContainer container = GraphQLDirectiveContainer.class.cast(schema.getType("Numb"));

        assertThat(container.getAppliedDirective("NumbDirective")).isNotNull();
        assertThat(((GraphQLEnumType) container).getValue("X").getDirective("EnumValueDirective")).isNotNull();
    }

    @Test
    @DisplayName("other type directives are captured")
    public void case3626() {
        var spec = TYPE_DIRECTIVES;
        var schema = schema(spec);
        GraphQLDirectiveContainer container = GraphQLDirectiveContainer.class.cast(schema.getType("Puter"));

        assertThat(container.getAppliedDirective("PuterDirective")).isNotNull();
        assertThat(((GraphQLInputObjectType) container).getField("inputField").getDirective("InputFieldDirective")).isNotNull();
    }

    @Test
    @DisplayName("field visibility is used")
    public void case3628() {
        var spec = DOCUMENTS.text("case3628-schema");
        var fieldVisibility = BlockedFields.newBlock().build();
        var schema = schema(spec, RuntimeWiring.newRuntimeWiring().fieldVisibility(fieldVisibility).build());

        assertThat(schema.getCodeRegistry().getFieldVisibility()).isEqualTo(fieldVisibility);
    }

    @Test
    @DisplayName("empty types are allowed and expanded")
    public void case3630() {
        var spec = DOCUMENTS.text("case3630-schema");
        var schema = schema(spec);
        assertThat(schema.getType("Query")).isInstanceOf(GraphQLObjectType.class);
        GraphQLObjectType query = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(query.getFieldDefinitions().size()).isEqualTo(2);
        assertThat(query.getInterfaces().size()).isEqualTo(1);
        assertThat(query.getInterfaces().get(0).getName()).isEqualTo("IAge");
    }

    @Test
    @DisplayName("interface extension types are combined")
    public void case3631() {
        var spec = DOCUMENTS.text("case3631-schema");
        var schema = schema(spec);
        GraphQLObjectType query = GraphQLObjectType.class.cast(schema.getType("Query"));

        assertThat(query.getFieldDefinitions().size()).isEqualTo(2);
        assertThat(query.getInterfaces().size()).isEqualTo(1);
        assertThat(query.getInterfaces().get(0).getName()).isEqualTo("IAgeAndHeight");
        assertThat((GraphQLInterfaceType.class.cast(query.getInterfaces().get(0))).getDirectivesByName()).containsKey("directive");
        assertThat((GraphQLInterfaceType.class.cast(query.getInterfaces().get(0))).getFieldDefinition("height").getDirectivesByName()).containsKey("directiveField");
    }

    @Test
    @DisplayName("union extension types are combined")
    public void case3632() {
        var spec = DOCUMENTS.text("case3632-schema");
        var schema = schema(spec);
        GraphQLUnionType unionType = GraphQLUnionType.class.cast(schema.getType("FooBar"));

        assertThat(unionType.getTypes().size()).isEqualTo(3);
        assertThat(unionType.getTypes().stream().anyMatch(typeName -> typeName.getName().equals("Foo"))).isTrue();
        assertThat(unionType.getTypes().stream().anyMatch(typeName -> typeName.getName().equals("Bar"))).isTrue();
        assertThat(unionType.getTypes().stream().anyMatch(typeName -> typeName.getName().equals("Baz"))).isTrue();
        assertThat(unionType.getDirectivesByName()).containsKey("directive");
    }

    @Test
    @DisplayName("empty union base definition gets member types from extension")
    public void case3633() {
        var spec = DOCUMENTS.text("case3633-schema");
        var schema = schema(spec);
        GraphQLUnionType unionType = GraphQLUnionType.class.cast(schema.getType("Pet"));

        assertThat(unionType.getTypes().stream().map(GraphQLNamedType::getName).toList()).isEqualTo(List.of("Cat", "Dog"));
    }

    @Test
    @DisplayName("empty union base definition gets member types from multiple extensions")
    public void case3634() {
        var spec = DOCUMENTS.text("case3634-schema");
        var schema = schema(spec);
        GraphQLUnionType unionType = GraphQLUnionType.class.cast(schema.getType("Pet"));

        assertThat(unionType.getTypes().stream().map(GraphQLNamedType::getName).toList()).isEqualTo(List.of("Cat", "Dog"));
    }

    @Test
    @DisplayName("enum extension types are combined")
    public void case3635() {
        var spec = DOCUMENTS.text("case3635-schema");
        var schema = schema(spec);
        GraphQLEnumType enumType = GraphQLEnumType.class.cast(schema.getType("Numb"));

        assertThat(enumType.getValues().size()).isEqualTo(4);
        assertThat(enumType.getValues().stream().anyMatch(typeName -> typeName.getName().equals("A"))).isTrue();
        assertThat(enumType.getValues().stream().anyMatch(typeName -> typeName.getName().equals("B"))).isTrue();
        assertThat(enumType.getValues().stream().anyMatch(typeName -> typeName.getName().equals("C"))).isTrue();
        assertThat(enumType.getValues().stream().anyMatch(typeName -> typeName.getName().equals("D"))).isTrue();
        assertThat(enumType.getDirectivesByName()).containsKey("directive");
    }

    @Test
    @DisplayName("input extension types are combined")
    public void case3636() {
        var spec = DOCUMENTS.text("case3636-schema");
        var schema = schema(spec);
        GraphQLInputObjectType inputObjectType = GraphQLInputObjectType.class.cast(schema.getType("Puter"));

        assertThat(inputObjectType.getFields().size()).isEqualTo(4);
        assertThat(inputObjectType.getFields().stream().anyMatch(typeName -> typeName.getName().equals("fieldA"))).isTrue();
        assertThat(inputObjectType.getFields().stream().anyMatch(typeName -> typeName.getName().equals("fieldB"))).isTrue();
        assertThat(inputObjectType.getFields().stream().anyMatch(typeName -> typeName.getName().equals("fieldC"))).isTrue();
        assertThat(inputObjectType.getFields().stream().anyMatch(typeName -> typeName.getName().equals("fieldD"))).isTrue();
        assertThat(inputObjectType.getDirectivesByName()).containsKey("directive");
    }

    @Test
    @DisplayName("arguments can have directives (which themselves can have arguments)")
    public void case3637() {
        var spec = DOCUMENTS.text("case3637-schema");
        var schema = schema(spec);
        GraphQLObjectType type = GraphQLObjectType.class.cast(schema.getType("Object"));
        var fieldDefinition = type.getFieldDefinition("field");
        var argStr = fieldDefinition.getArgument("argStr");
        var argInt = fieldDefinition.getArgument("argInt");

        assertThat(argStr.getDirectives().size()).isEqualTo(2);
        assertThat(argStr.getDirective("strDirective")).isNotNull();
        assertThat(argStr.getDirective("secondDirective")).isNotNull();
        assertThat(argInt.getDirectives().size()).isEqualTo(2);
        assertThat(argInt.getDirective("thirdDirective")).isNotNull();
        var intDirective = argInt.getDirective("intDirective");
        var intAppliedDirective = argInt.getAppliedDirective("intDirective");
        assertThat(intAppliedDirective.getName()).isEqualTo("intDirective");
        assertThat(intAppliedDirective.getArguments().size()).isEqualTo(1);
        var directiveArg = intAppliedDirective.getArgument("inception");
        assertThat(directiveArg.getName()).isEqualTo("inception");
        assertThat(directiveArg.getType()).isEqualTo(GraphQLBoolean);
        assertThat(printAst(Node.class.cast(directiveArg.getArgumentValue().getValue()))).isEqualTo("true");
        assertThat(intDirective.getArgument("inception").getArgumentDefaultValue().getValue()).isNull();
    }

    @Test
    @DisplayName("directives definitions can be made")
    public void case3638() {
        var spec = DOCUMENTS.text("case3638-schema");
        var options = defaultOptions();
        var registry = new SchemaParser().parse(spec);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        var directive = schema.getDirective("testDirective");
        assertThat(directive.getName()).isEqualTo("testDirective");
        assertThat(directive.validLocations()).isEqualTo(EnumSet.of(
                Introspection.DirectiveLocation.SCHEMA,
                Introspection.DirectiveLocation.SCALAR,
                Introspection.DirectiveLocation.OBJECT,
                Introspection.DirectiveLocation.FIELD_DEFINITION,
                Introspection.DirectiveLocation.ARGUMENT_DEFINITION,
                Introspection.DirectiveLocation.INTERFACE,
                Introspection.DirectiveLocation.UNION,
                Introspection.DirectiveLocation.ENUM,
                Introspection.DirectiveLocation.ENUM_VALUE,
                Introspection.DirectiveLocation.INPUT_OBJECT,
                Introspection.DirectiveLocation.INPUT_FIELD_DEFINITION));
        assertThat(directive.getArgument("knownArg").getType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(directive.getArgument("knownArg").getArgumentDefaultValue().getValue()))).isEqualTo("\"defaultValue\"");
    }

    @Test
    @DisplayName("directive definitions don't have to provide default values")
    public void case3639() {
        var spec = DOCUMENTS.text("case3639-schema");
        var options = defaultOptions();
        var registry = new SchemaParser().parse(spec);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        var directiveTest1 = schema.getDirective("test1");
        assertThat(GraphQLNonNull.nonNull(GraphQLBoolean).isEqualTo(directiveTest1.getArgument("include").getType())).isTrue();
        assertThat(directiveTest1.getArgument("include").getArgumentDefaultValue().getValue()).isNull();
        var appliedDirective1 = schema.getObjectType("Query").getFieldDefinition("f1").getAppliedDirective("test1");
        assertThat(printAst(Node.class.cast(appliedDirective1.getArgument("include").getArgumentValue().getValue()))).isEqualTo("false");
        var directiveTest2 = schema.getDirective("test2");
        assertThat(GraphQLNonNull.nonNull(GraphQLBoolean).isEqualTo(directiveTest2.getArgument("include").getType())).isTrue();
        assertThat(printAst(Node.class.cast(directiveTest2.getArgument("include").getArgumentDefaultValue().getValue()))).isEqualTo("true");
        var appliedDirective2 = schema.getObjectType("Query").getFieldDefinition("f2").getAppliedDirective("test2");
        assertThat(printAst(Node.class.cast(appliedDirective2.getArgument("include").getArgumentValue().getValue()))).isEqualTo("true");
    }

    @Test
    @DisplayName("missing directive arguments are transferred as are default values")
    public void case3640() {
        var spec = DOCUMENTS.text("case3640-schema");
        var options = defaultOptions();
        var registry = new SchemaParser().parse(spec);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        var directive = schema.getObjectType("Query").getFieldDefinition("f").getDirective("testDirective");
        assertThat(directive.getArgument("knownArg1").getType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(directive.getArgument("knownArg1").getArgumentDefaultValue().getValue()))).isEqualTo("\"defaultValue1\"");
        var appliedDirective = schema.getObjectType("Query").getFieldDefinition("f").getAppliedDirective("testDirective");
        assertThat(printAst(Node.class.cast(appliedDirective.getArgument("knownArg1").getArgumentValue().getValue()))).isEqualTo("\"overrideVal1\"");
        assertThat(directive.getArgument("knownArg2").getType()).isEqualTo(GraphQLInt);
        assertThat(printAst(Node.class.cast(directive.getArgument("knownArg2").getArgumentDefaultValue().getValue()))).isEqualTo("666");
        assertThat(printAst(Node.class.cast(appliedDirective.getArgument("knownArg2").getArgumentValue().getValue()))).isEqualTo("666");
        assertThat(directive.getArgument("knownArg3").getType()).isEqualTo(GraphQLString);
        assertThat(directive.getArgument("knownArg3").getArgumentDefaultValue().getValue()).isNull();
        assertThat(appliedDirective.getArgument("knownArg3").getArgumentValue().getValue()).isNull();
    }

    @Test
    @DisplayName("deprecated directive is implicit")
    public void case3641() {
        var spec = DOCUMENTS.text("case3641-schema");
        var options = defaultOptions();
        var registry = new SchemaParser().parse(spec);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        var f1 = schema.getObjectType("Query").getFieldDefinition("f1");
        assertThat(f1.getDeprecationReason()).isEqualTo("No longer supported");
        var directive = f1.getDirective("deprecated");
        assertThat(printAst(Node.class.cast(directive.getArgument("reason").getArgumentDefaultValue().getValue()))).isEqualTo("\"No longer supported\"");
        assertThat(directive.validLocations().stream().map(Introspection.DirectiveLocation::name).toList()).isEqualTo(List.of(Introspection.DirectiveLocation.FIELD_DEFINITION.name()));
        var appliedDirective = f1.getAppliedDirective("deprecated");
        assertThat(appliedDirective.getName()).isEqualTo("deprecated");
        assertThat(appliedDirective.getArgument("reason").getType()).isInstanceOf(GraphQLNonNull.class);
        assertThat((GraphQLNonNull.class.cast(appliedDirective.getArgument("reason").getType())).getWrappedType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(appliedDirective.getArgument("reason").getArgumentValue().getValue()))).isEqualTo("\"No longer supported\"");
        var f2 = schema.getObjectType("Query").getFieldDefinition("f2");

        assertThat(f2.getDeprecationReason()).isEqualTo("Just because");
        var appliedDirective2 = f2.getAppliedDirective("deprecated");
        assertThat(appliedDirective2.getName()).isEqualTo("deprecated");
        assertThat(appliedDirective2.getArgument("reason").getType()).isInstanceOf(GraphQLNonNull.class);
        assertThat((GraphQLNonNull.class.cast(appliedDirective2.getArgument("reason").getType())).getWrappedType()).isEqualTo(GraphQLString);
        assertThat(printAst(Node.class.cast(appliedDirective2.getArgument("reason").getArgumentValue().getValue()))).isEqualTo("\"Just because\"");
        var directive2 = f2.getDirective("deprecated");
        assertThat(printAst(Node.class.cast(directive2.getArgument("reason").getArgumentDefaultValue().getValue()))).isEqualTo("\"No longer supported\"");
        assertThat(directive2.validLocations().stream().map(Introspection.DirectiveLocation::name).toList()).isEqualTo(List.of(Introspection.DirectiveLocation.FIELD_DEFINITION.name()));
    }

    @Test
    @DisplayName("does not break for circular references to interfaces")
    public void case3642() {
        var spec = DOCUMENTS.text("case3642-schema");
        var types = new SchemaParser().parse(spec);
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", typeWiring -> typeWiring.dataFetcher("hello", env -> "Hello, world"))
                .type("MyInterface", typeWiring -> typeWiring.typeResolver(env -> null))
                .build();
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(types, wiring);

        assertThat(schema).isNotNull();
    }

    @Test
    @DisplayName("extensions are captured into runtime objects")
    public void case3644() {
        var sdl = DOCUMENTS.text("case3644-schema");
        var wiringFactory = new ScalarAstFixtureWiring();
        var runtimeWiring = RuntimeWiring.newRuntimeWiring()
                .wiringFactory(wiringFactory)
                .build();
        var options = defaultOptions();
        var types = new SchemaParser().parse(sdl);
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(options, types, runtimeWiring);

        assertThat(schema).isNotNull();
        assertThat((GraphQLObjectType.class.cast(schema.getType("Query"))).getExtensionDefinitions().size()).isEqualTo(2);
        assertThat((GraphQLEnumType.class.cast(schema.getType("Enum"))).getExtensionDefinitions().size()).isEqualTo(1);
        assertThat((GraphQLInterfaceType.class.cast(schema.getType("Interface"))).getExtensionDefinitions().size()).isEqualTo(2);
        assertThat((GraphQLUnionType.class.cast(schema.getType("Union"))).getExtensionDefinitions().size()).isEqualTo(1);
        assertThat((GraphQLInputObjectType.class.cast(schema.getType("Input"))).getExtensionDefinitions().size()).isEqualTo(3);
        assertThat((GraphQLScalarType.class.cast(schema.getType("Scalar"))).getExtensionDefinitions().size()).isEqualTo(1);
    }

    @Test
    @DisplayName("schema extensions and directives can be generated")
    public void case3645() {
        var sdl = DOCUMENTS.text("case3645-schema");
        var typeDefinitionRegistry = new SchemaParser().parse(sdl);
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(typeDefinitionRegistry, RuntimeWiring.MOCKED_WIRING);

        assertThat(schema.getQueryType().getName()).isEqualTo("Query");
        assertThat(schema.getMutationType().getName()).isEqualTo("Mutation");
        var directives = schema.getSchemaDirectives();

        assertThat(directives.size()).isEqualTo(3);
        assertThat(schema.getSchemaDirective("sd1")).isNotNull();
        assertThat(schema.getSchemaDirective("sd2")).isNotNull();
        assertThat(schema.getSchemaDirective("sd3")).isNotNull();
        var directivesMap = schema.getSchemaDirectiveByName();

        assertThat(directives.size()).isEqualTo(3);
        assertThat(directivesMap.get("sd1")).isNotNull();
        assertThat(directivesMap.get("sd2")).isNotNull();
        assertThat(directivesMap.get("sd3")).isNotNull();
        directives = schema.getDirectives();

        assertThat(directives.size()).isEqualTo(10);
        var directiveNames = directives.stream().map(GraphQLNamedSchemaElement::getName).toList();
        assertThat(directiveNames).contains("include");
        assertThat(directiveNames).contains("skip");
        assertThat(directiveNames).contains("defer");
        assertThat(directiveNames).contains("deprecated");
        assertThat(directiveNames).contains("specifiedBy");
        assertThat(directiveNames).contains("oneOf");
        assertThat(directiveNames).contains("sd1");
        assertThat(directiveNames).contains("sd2");
        assertThat(directiveNames).contains("sd3");
        directivesMap = schema.getDirectivesByName();

        assertThat(directivesMap.size()).isEqualTo(10);
        assertThat(directivesMap).containsKey("include");
        assertThat(directivesMap).containsKey("skip");
        assertThat(directivesMap).containsKey("defer");
        assertThat(directivesMap).containsKey("deprecated");
        assertThat(directivesMap).containsKey("oneOf");
        assertThat(directivesMap).containsKey("sd1");
        assertThat(directivesMap).containsKey("sd2");
        assertThat(directivesMap).containsKey("sd3");
    }

    @Test
    @DisplayName("directive arg descriptions are captured correctly")
    public void case3646() {
        var spec = DOCUMENTS.text("case3646-schema");
        var schema = schema(spec);

        assertThat(schema.getDirective("MyDirective").getArgument("arg").getDescription()).isEqualTo("DOC");
    }

    @Test
    @DisplayName("capture DirectiveDefinitions")
    public void case3647() {
        var spec = DOCUMENTS.text("case3647-schema");
        var schema = schema(spec);
        var directiveDefinition = schema.getDirective("MyDirective").getDefinition();

        assertThat(directiveDefinition).isNotNull();
        assertThat(directiveDefinition.getName()).isEqualTo("MyDirective");
    }

    @Test
    @DisplayName("directive with enum args")
    public void case3648() {
        var spec = DOCUMENTS.text("case3648-schema");
        var schema = schema(spec);
        var directive = schema.getDirective("myDirective");

        assertThat(directive).isNotNull();
        assertThat(GraphQLTypeUtil.simplePrint(directive.getArgument("enumArguments").getType())).isEqualTo("[SomeEnum!]");
        assertThat(printAst(Node.class.cast(directive.getArgument("enumArguments").getArgumentDefaultValue().getValue()))).isEqualTo("[]");
    }

    @Test
    @DisplayName("scalar used as output is not in additional types")
    public void case3649() {
        var spec = DOCUMENTS.text("case3649-schema");
        var schema = schema(spec);

        assertThat(schema.getType("UsedScalar")).isNotNull();
        assertThat(schema.getAdditionalTypes().stream().map(type -> GraphQLTypeUtil.simplePrint(type)).filter(name -> name.equals("UsedScalar")).findFirst().orElse(null)).isNull();
    }

    @Test
    @DisplayName("scalar used as input is not in additional types")
    public void case3650() {
        var spec = DOCUMENTS.text("case3650-schema");
        var schema = schema(spec);

        assertThat(schema.getType("UsedScalar")).isNotNull();
        assertThat(schema.getAdditionalTypes().stream().map(type -> GraphQLTypeUtil.simplePrint(type)).filter(name -> name.equals("UsedScalar")).findFirst().orElse(null)).isNull();
    }

    @Test
    @DisplayName("unused scalar is not ignored and provided as additional type")
    public void case3651() {
        var spec = DOCUMENTS.text("case3651-schema");
        var schema = schema(spec);

        assertThat(schema.getType("UnusedScalar")).isNotNull();
        assertThat(schema.getAdditionalTypes().stream().map(type -> GraphQLTypeUtil.simplePrint(type)).filter(name -> name.equals("UnusedScalar")).findFirst().orElse(null)).isNotNull();
    }

    @Test
    @DisplayName("interface can be implemented with additional optional arguments")
    public void case3652() {
        var spec = DOCUMENTS.text("case3652-schema");
        var schema = schema(spec);

        assertThat((GraphQLObjectType.class.cast(schema.getType("Car"))).getFieldDefinition("name").getArgument("charLimit")).isNotNull();
        assertThat((GraphQLObjectType.class.cast(schema.getType("Car"))).getInterfaces().size()).isEqualTo(1);
        assertThat((GraphQLInterfaceType.class.cast(schema.getType("Vehicle"))).getFieldDefinition("name").getArguments().size()).isEqualTo(0);
    }

    @Test
    @DisplayName("extended enums work as expected for arg values")
    public void case3653() {
        var spec = DOCUMENTS.text("case3653-schema");
        var schema = schema(spec);

        var enumType = GraphQLEnumType.class.cast(schema.getType("AuthRoles"));
        var listOfEnumValues = enumType.getValues().stream().map(GraphQLEnumValueDefinition::getValue).map(String.class::cast).toList();
        assertThat(listOfEnumValues.stream().sorted().toList()).isEqualTo(List.of("AUTHENTICATED", "USER"));
    }

    @Test
    @DisplayName("extended input objects work as expected for arg values")
    public void case3654() {
        var spec = DOCUMENTS.text("case3654-schema");
        var schema = schema(spec);

        var inputType = GraphQLInputObjectType.class.cast(schema.getType("ArgInput"));
        var listOfEnumValues = inputType.getFieldDefinitions().stream().map(GraphQLNamedSchemaElement::getName).toList();
        assertThat(listOfEnumValues.stream().sorted().toList()).isEqualTo(List.of("fieldA", "fieldB"));
    }

    @Test
    @DisplayName("custom scalars can be used in schema generation as directive args")
    public void case3659() {
        var sdl = DOCUMENTS.text("case3659-schema");
        var runtimeWiring = RuntimeWiring.newRuntimeWiring().scalar(scalarFixture("MyType")).build();
        var schema = schema(sdl, runtimeWiring);

        assertThat(schema.getType("MyType")).isInstanceOf(GraphQLScalarType.class);
    }

    @Test
    @DisplayName("1498 - order of arguments should not matter")
    public void case3660() {
        var sdl = DOCUMENTS.text("case3660-schema");
        var schema = schema(sdl);

        assert1498Shape(schema);
        sdl = DOCUMENTS.text("case3660-schema-2");
        schema = schema(sdl);

        assert1498Shape(schema);
    }

    @Test
    @DisplayName("comments as descriptions disabled")
    public void case3661() {
        var sdl = DOCUMENTS.text("case3661-schema");
        var registry = new SchemaParser().parse(sdl);
        var options = defaultOptions().useCommentsAsDescriptions(false);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(schema.getQueryType().getFieldDefinition("test").getDescription()).isNull();
        assertThat(schema.getQueryType().getFieldDefinition("test2").getDescription()).isEqualTo("Description");
    }

    @Test
    @DisplayName("ast definition capture can be disabled")
    public void case3662() {
        var sdl = DOCUMENTS.text("case3662-schema");
        var registry = new SchemaParser().parse(sdl);
        var options = defaultOptions().captureAstDefinitions(false);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(schema.getQueryType().getDefinition()).isNull();
        assertThat(schema.getQueryType().getExtensionDefinitions()).isEqualTo(List.of());
        assertThat(schema.getQueryType().getFieldDefinition("test").getDefinition()).isNull();
        registry = new SchemaParser().parse(sdl);
        options = defaultOptions();
        schema = new SchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(options.isCaptureAstDefinitions()).isTrue();
        assertThat(schema.getQueryType().getDefinition()).isNotNull();
        assertThat(schema.getQueryType().getExtensionDefinitions().size()).isEqualTo(1);
        assertThat(schema.getQueryType().getFieldDefinition("test").getDefinition()).isNotNull();
    }

    @Test
    @DisplayName("scalar AST capture is #captureAstDefinitions with prepopulated wiring #prepopulated")
    public void case3663() {
        var registry = new SchemaParser().parse(SCALAR_AST);
        var definition = registry.scalars().get("Custom");
        var extensions = registry.scalarTypeExtensions().get("Custom");
        var scalar = scalarFixture("Custom");
        var wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar).build();
        var options = defaultOptions().captureAstDefinitions(true);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, wiring);
        var result = GraphQLScalarType.class.cast(schema.getType("Custom"));

        assertThat(result.getSpecifiedByUrl()).isEqualTo("https://example.com/custom");
        assertThat(result.getDefinition()).isSameAs(definition);
        assertThat(result.getExtensionDefinitions().size()).isEqualTo(1);
        assertThat(result.getExtensionDefinitions().get(0)).isSameAs(extensions.get(0));
        assertThat(scalar.getExtensionDefinitions().size()).isEqualTo(0);
    }

    @Test
    @DisplayName("scalar AST capture is #captureAstDefinitions with prepopulated wiring #prepopulated")
    public void case3664() {
        var registry = new SchemaParser().parse(SCALAR_AST);
        var definition = registry.scalars().get("Custom");
        var extensions = registry.scalarTypeExtensions().get("Custom");
        var scalar = scalarFixture("Custom");
        var wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar).build();
        var options = defaultOptions().captureAstDefinitions(false);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, wiring);
        var result = GraphQLScalarType.class.cast(schema.getType("Custom"));

        assertThat(result.getSpecifiedByUrl()).isEqualTo("https://example.com/custom");
        assertThat(result.getDefinition()).isNull();
        assertThat(result.getExtensionDefinitions().size()).isEqualTo(0);
        assertThat(scalar.getExtensionDefinitions().size()).isEqualTo(0);
    }

    @Test
    @DisplayName("scalar AST capture is #captureAstDefinitions with prepopulated wiring #prepopulated")
    public void case3665() {
        var registry = new SchemaParser().parse(SCALAR_AST);
        var definition = registry.scalars().get("Custom");
        var extensions = registry.scalarTypeExtensions().get("Custom");
        var scalar = scalarFixture("Custom").transform(builder -> builder.definition(definition).extensionDefinitions(extensions));
        var wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar).build();
        var options = defaultOptions().captureAstDefinitions(true);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, wiring);
        var result = GraphQLScalarType.class.cast(schema.getType("Custom"));

        assertThat(result.getSpecifiedByUrl()).isEqualTo("https://example.com/custom");
        assertThat(result.getDefinition()).isSameAs(definition);
        assertThat(result.getExtensionDefinitions().size()).isEqualTo(1);
        assertThat(result.getExtensionDefinitions().get(0)).isSameAs(extensions.get(0));
        assertThat(scalar.getExtensionDefinitions().size()).isEqualTo(1);
    }

    @Test
    @DisplayName("scalar AST capture is #captureAstDefinitions with prepopulated wiring #prepopulated")
    public void case3666() {
        var registry = new SchemaParser().parse(SCALAR_AST);
        var definition = registry.scalars().get("Custom");
        var extensions = registry.scalarTypeExtensions().get("Custom");
        var scalar = scalarFixture("Custom").transform(builder -> builder.definition(definition).extensionDefinitions(extensions));
        var wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar).build();
        var options = defaultOptions().captureAstDefinitions(false);
        var schema = new SchemaGenerator().makeExecutableSchema(options, registry, wiring);
        var result = GraphQLScalarType.class.cast(schema.getType("Custom"));

        assertThat(result.getSpecifiedByUrl()).isEqualTo("https://example.com/custom");
        assertThat(result.getDefinition()).isNull();
        assertThat(result.getExtensionDefinitions().size()).isEqualTo(0);
        assertThat(scalar.getExtensionDefinitions().size()).isEqualTo(1);
    }

    @Test
    @DisplayName("classCastException when interface extension is before base and has recursion")
    public void case3667() {
        var spec = DOCUMENTS.text("case3667-schema");
        var rebuiltSchema = schema(spec);

        assertThat(rebuiltSchema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("skip and include should be added to the schema only if not already defined")
    public void case3668() {
        var sdl = DOCUMENTS.text("case3668-schema");
        var schema = schema(sdl);

        assertThat(schema.getDirectives().stream().filter(directive -> directive.getName().equals("skip")).count()).isEqualTo(1);
        assertThat(schema.getDirectives().stream().filter(directive -> directive.getName().equals("include")).count()).isEqualTo(1);
        var newSchema = GraphQLSchema.newSchema(schema).build();

        assertThat(newSchema.getDirectives().stream().filter(directive -> directive.getName().equals("skip")).count()).isEqualTo(1);
        assertThat(newSchema.getDirectives().stream().filter(directive -> directive.getName().equals("include")).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("oneOf directive is available implicitly")
    public void case3669() {
        var sdl = DOCUMENTS.text("case3669-schema");
        var schema = schema(sdl);

        assertThat(schema.getDirectives().stream().filter(directive -> directive.getName().equals("oneOf")).count()).isEqualTo(1);
        GraphQLInputObjectType inputObjectType = schema.getTypeAs("OneOfInputType");
        assertThat(inputObjectType.isOneOf()).isTrue();
        assertThat(inputObjectType.hasAppliedDirective("oneOf")).isTrue();
    }

    @Test
    @DisplayName("should throw IllegalArgumentException when withValidation is false")
    public void case3670() {
        var sdl = DOCUMENTS.text("case3670-schema");
        var options = SchemaGenerator.Options.defaultOptions().withValidation(false);

        RuntimeException failure = null;
        try {
            new SchemaGenerator().makeExecutableSchema(options, new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
        } catch (RuntimeException exception) {
            failure = exception;
        }
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    private static void commonSchemaAsserts(GraphQLSchema schema) {
        assertThat(schema.getQueryType().getName()).isEqualTo("Query");
        assertThat(schema.getMutationType().getName()).isEqualTo("Mutation");
        var postField = schema.getQueryType().getFieldDefinition("posts");
        assertThat(postField.getType()).isInstanceOf(GraphQLList.class);
        assertThat(GraphQLTypeUtil.simplePrint(GraphQLTypeUtil.unwrapAll(postField.getType()))).isEqualTo("Post");
        var authorField = schema.getQueryType().getFieldDefinition("author");
        assertThat(GraphQLTypeUtil.simplePrint(authorField.getType())).isEqualTo("Author");
        assertThat(authorField.getDescription()).isEqualTo(" author query must receive an id as argument");
        assertThat(authorField.getArguments().get(0).getName()).isEqualTo("id");
        assertThat(authorField.getArguments().get(0).getType()).isInstanceOf(GraphQLNonNull.class);
        assertThat(GraphQLTypeUtil.simplePrint(GraphQLTypeUtil.unwrapAll(authorField.getArguments().get(0).getType()))).isEqualTo("Int");
        GraphQLObjectType postType = GraphQLObjectType.class.cast(schema.getType("Post"));
        assertThat(postType.getName()).isEqualTo("Post");
        assertThat(postType.getDefinition().getName()).isEqualTo("Post");
        assertThat(postType.getFieldDefinition("author").getType()).isInstanceOf(GraphQLNonNull.class);
        assertThat(GraphQLTypeUtil.simplePrint((GraphQLNonNull.class.cast(postType.getFieldDefinition("author").getType())).getWrappedType())).isEqualTo("Author");
        assertThat(postType.getFieldDefinition("author").getDefinition().getName()).isEqualTo("author");
        GraphQLObjectType authorType = GraphQLObjectType.class.cast(schema.getType("Author"));
        assertThat(authorType.getName()).isEqualTo("Author");
        assertThat(authorType.getFieldDefinition("posts").getType()).isInstanceOf(GraphQLNonNull.class);
        var wrappedList = (GraphQLNonNull.class.cast(authorType.getFieldDefinition("posts").getType())).getWrappedType();
        assertThat(wrappedList).isInstanceOf(GraphQLList.class);
        assertThat(GraphQLTypeUtil.simplePrint((GraphQLList.class.cast(wrappedList)).getWrappedType())).isEqualTo("Post");
        var upvotePostField = schema.getMutationType().getFieldDefinition("upvotePost");
        var upvotePostFieldArg = upvotePostField.getArguments().get(0);
        assertThat(upvotePostFieldArg.getName()).isEqualTo("upvoteArgs");
        assertThat(upvotePostFieldArg.getType()).isInstanceOf(GraphQLNonNull.class);
        assertThat(GraphQLTypeUtil.simplePrint(GraphQLTypeUtil.unwrapAll(upvotePostFieldArg.getType()))).isEqualTo("PostUpVote");
        var inputObjectType = GraphQLInputObjectType.class.cast(GraphQLTypeUtil.unwrapAll(upvotePostFieldArg.getType()));
        assertThat(inputObjectType.getDefinition().getName()).isEqualTo("PostUpVote");
        assertThat(GraphQLTypeUtil.simplePrint(inputObjectType.getField("postId").getType())).isEqualTo("ID");
        assertThat(GraphQLTypeUtil.simplePrint(inputObjectType.getField("votes").getType())).isEqualTo("Int");
        assertThat(inputObjectType.getField("votes").getDefinition().getName()).isEqualTo("votes");
        var queryType = schema.getQueryType();
        assertThat(queryType.getDescription()).isEqualTo(" the schema allows the following query\n to be made");
    }

    private static void assert1498Shape(GraphQLSchema schema) {
        var actualSalesTL = schema.getObjectType("ActualSalesTimeline");
        var entryGroupsField = actualSalesTL.getField("entryGroups");
        var groupByArg = entryGroupsField.getArgument("groupBy");
        var filterArg = entryGroupsField.getArgument("filter");
        GraphQLInputObjectType groupArgType = GraphQLTypeUtil.unwrapAllAs(groupByArg.getType());
        assertThat(groupArgType.getName()).isEqualTo("TimelineDimension");
        GraphQLInputObjectType filterArgType = GraphQLTypeUtil.unwrapAllAs(filterArg.getType());
        assertThat(filterArgType.getName()).isEqualTo("TimelineDimensionPredicate");
    }


    private static GraphQLSchema schema(String sdl) {
        return schema(sdl, RuntimeWiring.newRuntimeWiring()
                .comparatorRegistry(GraphqlTypeComparatorRegistry.BY_NAME_REGISTRY)
                .wiringFactory(new MockedWiringFactory())
                .build());
    }

    private static GraphQLSchema schema(String sdl, RuntimeWiring wiring) {
        return new SchemaGenerator().makeExecutableSchema(defaultOptions().captureAstDefinitions(true), new SchemaParser().parse(sdl), wiring);
    }

    private static GraphQLScalarType scalarFixture(String name) {
        return GraphQLScalarType.newScalar().name(name).description(name).coercing(new JsonFixtureCoercing()).build();
    }
}

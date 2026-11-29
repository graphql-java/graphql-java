package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaDirectiveCallbackFactory;
import graphql.contract.helper.SchemaDirectiveCallbacks;
import graphql.contract.helper.SchemaDirectiveWiringRecorder;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.MockedWiringFactory;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.Scalars.GraphQLString;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDirectiveWiringContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-directive-wiring-documents.yaml");
    private static final String APPLIED_DIRECTIVES = DOCUMENTS.text("applied-directives");

    @Test
    @DisplayName("can capture applied directives and legacy directives")
    public void case3577() {
        var schema = schema(APPLIED_DIRECTIVES, SchemaGenerator.Options.defaultOptions(), RuntimeWiring.MOCKED_WIRING);
        var field = schema.getQueryType().getField("field");
        var complexField = schema.getQueryType().getField("complexField");
        var bar = schema.getObjectType("Bar");

        assertDirectiveDefinitions(schema);
        assertThat(names(field.getDirectives())).containsExactlyInAnyOrder("bar", "foo");
        assertThat(names(field.getAppliedDirectives())).containsExactlyInAnyOrder("bar", "foo");
        assertThat(names(bar.getDirectives())).containsExactly("foo");
        assertThat(names(bar.getAppliedDirectives())).containsExactly("foo");
        assertAppliedArguments(field.getAppliedDirective("foo"), "arg2Value", "fooArg1Value");
        assertAppliedArguments(bar.getAppliedDirective("foo"), "BarTypeValue", "arg2Value");

        var arguments = complexField.getAppliedDirective("complex").getArguments();
        assertThat(names(arguments)).containsExactly("complexArg1");
        assertThat(arguments.get(0).<Map<String, Object>>getValue()).isEqualTo(Map.of(
                "name", "Boris", "address", Map.of("number", 10, "street", "Downing St", "town", "London")));
    }

    @Test
    @DisplayName("can capture ONLY applied directives")
    public void case3578() {
        var defaultOptions = SchemaGenerator.Options.defaultOptions();
        assertThat(defaultOptions.isUseAppliedDirectivesOnly()).isFalse();

        var schema = schema(APPLIED_DIRECTIVES, defaultOptions.useAppliedDirectivesOnly(true), RuntimeWiring.MOCKED_WIRING);
        var field = schema.getQueryType().getField("field");
        var bar = schema.getObjectType("Bar");

        assertDirectiveDefinitions(schema);
        assertThat(field.getDirectives()).isEmpty();
        assertThat(names(field.getAppliedDirectives())).containsExactlyInAnyOrder("bar", "foo");
        assertThat(bar.getDirectives()).isEmpty();
        assertThat(names(bar.getAppliedDirectives())).containsExactly("foo");
        assertAppliedArguments(field.getAppliedDirective("foo"), "arg2Value", "fooArg1Value");
    }

    @Test
    @DisplayName("will trace down into each directive callback")
    public void case3579() {
        var sdl = DOCUMENTS.text("case3579-schema");
        var recorder = new SchemaDirectiveWiringRecorder();
        var scalar = GraphQLScalarType.newScalar().name("ScalarType").coercing(GraphQLString.getCoercing()).build();
        var builder = RuntimeWiring.newRuntimeWiring().scalar(scalar).wiringFactory(new MockedWiringFactory());
        List.of("fieldDirective", "argumentDirective", "objectDirective", "interfaceDirective", "unionDirective",
                "inputDirective", "inputFieldDirective", "enumDirective", "enumValueDirective", "scalarDirective")
                .forEach(name -> builder.directive(name, recorder));

        var schema = schema(sdl, SchemaGenerator.Options.defaultOptions(), builder.build());

        assertThat(schema).isNotNull();
        assertThat(recorder.visited()).containsExactlyInAnyOrder(
                "ObjectType", "field1", "field2", "argument1", "argument2", "InterfaceType", "interfaceField1",
                "interfaceField2", "iArgument1", "iArgument2", "UnionType", "InputType", "inputField1", "inputField2",
                "circularInputField", "indirectInputField1", "EnumType", "enumVal1", "enumVal2", "ScalarType");
        recorder.visited().forEach(name -> assertThat(recorder.target(name)).isEqualTo(name));
        assertHierarchy(recorder, "ObjectType", List.of("ObjectType"));
        assertHierarchy(recorder, "field1", List.of("field1", "ObjectType"));
        assertHierarchy(recorder, "field3", null);
        assertHierarchy(recorder, "argument1", List.of("argument1", "field3", "ObjectType"));
        assertHierarchy(recorder, "argument2", List.of("argument2", "field3", "ObjectType"));
        assertHierarchy(recorder, "InterfaceType", List.of("InterfaceType"));
        assertHierarchy(recorder, "interfaceField1", List.of("interfaceField1", "InterfaceType"));
        assertHierarchy(recorder, "interfaceField3", null);
        assertHierarchy(recorder, "iArgument1", List.of("iArgument1", "interfaceField3", "InterfaceType"));
        assertHierarchy(recorder, "iArgument2", List.of("iArgument2", "interfaceField3", "InterfaceType"));
        assertHierarchy(recorder, "EnumType", List.of("EnumType"));
        assertHierarchy(recorder, "enumVal1", List.of("enumVal1", "EnumType"));
        assertHierarchy(recorder, "enumVal2", List.of("enumVal2", "EnumType"));
        assertHierarchy(recorder, "InputType", List.of("InputType"));
        assertHierarchy(recorder, "inputField1", List.of("inputField1", "InputType"));
        assertHierarchy(recorder, "inputField2", List.of("inputField2", "InputType"));
        assertHierarchy(recorder, "UnionType", List.of("UnionType"));
        assertHierarchy(recorder, "ScalarType", List.of("ScalarType"));
        assertHierarchy(recorder, "Query", null);
        assertThat(recorder.field("argument1")).isEqualTo("field3");
        assertThat(recorder.container("argument1")).isEqualTo("ObjectType");
        assertThat(recorder.field("argument2")).isEqualTo("field3");
        assertThat(recorder.container("argument2")).isEqualTo("ObjectType");
        assertThat(recorder.field("field2")).isEqualTo("field2");
        assertThat(recorder.container("field2")).isEqualTo("ObjectType");
        assertThat(recorder.field("ObjectType")).isNull();
        assertThat(recorder.container("ObjectType")).isEqualTo("ObjectType");
    }

    @Test
    @DisplayName("parent and child element directives can be accessed")
    public void case3585() {
        var sdl = DOCUMENTS.text("case3585-schema");
        var fields = new AtomicInteger();
        var arguments = new AtomicInteger();
        var callbacks = new SchemaDirectiveCallbacks(
                environment -> verifyField(environment, fields),
                SchemaDirectiveWiringEnvironment::getElement,
                environment -> verifyArgument(environment, arguments));

        var wiring = RuntimeWiring.newRuntimeWiring().directiveWiring(callbacks).build();
        var schema = schema(sdl, SchemaGenerator.Options.defaultOptions(), wiring);

        assertThat(schema).isNotNull();
        assertThat(fields.get()).isEqualTo(1);
        assertThat(arguments.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("can change elements and rebuild the schema")
    public void case3587() {
        var sdl = DOCUMENTS.text("case3587-schema");
        var callbacks = new SchemaDirectiveCallbacks(
                environment -> environment.getElement().transform(builder -> builder.name(reverse(environment.getElement().getName()))),
                environment -> environment.getElement().transform(builder -> builder.name(reverse(environment.getElement().getName()))),
                environment -> environment.getElement().transform(builder -> builder.name(reverse(environment.getElement().getName()))));
        var directWiring = RuntimeWiring.newRuntimeWiring().directiveWiring(callbacks).build();
        var factoryWiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new SchemaDirectiveCallbackFactory(callbacks)).build();

        var directlyWired = schema(sdl, SchemaGenerator.Options.defaultOptions(), directWiring);
        var factoryWired = schema(sdl, SchemaGenerator.Options.defaultOptions(), factoryWiring);

        assertReversedNames(directlyWired);
        assertReversedNames(factoryWired);
    }

    private static GraphQLSchema schema(String sdl, SchemaGenerator.Options options, RuntimeWiring wiring) {
        return new SchemaGenerator().makeExecutableSchema(options, new SchemaParser().parse(sdl), wiring);
    }

    private static List<String> names(Collection<? extends GraphQLNamedSchemaElement> elements) {
        return elements.stream().map(GraphQLNamedSchemaElement::getName).toList();
    }

    private static void assertDirectiveDefinitions(GraphQLSchema schema) {
        assertThat(names(schema.getDirectives())).containsExactlyInAnyOrder("bar", "complex", "defer", "deprecated",
                "experimental_disableErrorPropagation", "foo", "include", "oneOf", "skip", "specifiedBy");
    }

    private static void assertAppliedArguments(GraphQLAppliedDirective directive, String firstValue, String secondValue) {
        assertThat(names(directive.getArguments())).containsExactlyInAnyOrder("arg1", "arg2");
        assertThat(directive.getArguments().stream().map(argument -> argument.<String>getValue()).toList())
                .containsExactlyInAnyOrder(firstValue, secondValue);
    }

    private static void assertHierarchy(SchemaDirectiveWiringRecorder recorder, String element, @Nullable List<String> expected) {
        assertThat(recorder.runtimeParents(element)).as("runtime parent tree for %s", element).isEqualTo(expected);
        assertThat(recorder.astParents(element)).as("AST parent tree for %s", element).isEqualTo(expected);
    }

    private static GraphQLFieldDefinition verifyField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> env, AtomicInteger fields) {
        fields.incrementAndGet();
        var field = env.getFieldDefinition();
        assertThat(env.getAppliedDirectives()).containsOnlyKeys("fieldDirective");
        assertThat(names(field.getDirectives())).containsExactly("fieldDirective");
        assertThat(field.getArguments().stream().flatMap(argument -> argument.getDirectives().stream())
                .map(GraphQLNamedSchemaElement::getName).toList()).containsExactlyInAnyOrder("argDirective1", "argDirective2", "argDirective3");
        assertThat(field.getArguments().stream().flatMap(argument -> argument.getAppliedDirectives().stream())
                .map(GraphQLNamedSchemaElement::getName).toList()).containsExactlyInAnyOrder("argDirective1", "argDirective2", "argDirective3");
        return env.getElement();
    }

    private static GraphQLArgument verifyArgument(SchemaDirectiveWiringEnvironment<GraphQLArgument> env, AtomicInteger arguments) {
        arguments.incrementAndGet();
        var argument = env.getElement();
        var expectedNames = argument.getName().equals("arg1") ? List.of("argDirective1", "argDirective2") : List.of("argDirective3");
        assertThat(env.getAppliedDirectives().keySet()).containsExactlyInAnyOrderElementsOf(expectedNames);
        var field = env.getFieldDefinition();
        assertThat(field).isNotNull();
        assertThat(names(field.getDirectives())).containsExactly("fieldDirective");
        return argument;
    }

    private static void assertReversedNames(GraphQLSchema schema) {
        var query = schema.getObjectType("yreuQ");
        assertThat(query).isNotNull();
        var field = query.getFieldDefinition("dleif");
        assertThat(field).isNotNull();
        assertThat(field.getArgument("gra")).isNotNull();
    }

    private static String reverse(String text) {
        return new StringBuilder(text).reverse().toString();
    }
}

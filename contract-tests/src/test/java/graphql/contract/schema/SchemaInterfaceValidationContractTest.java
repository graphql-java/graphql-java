package graphql.contract.schema;

import graphql.Internal;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.validation.InvalidSchemaException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLNonNull.nonNull;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaInterfaceValidationContractTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource({"both, 100, 150", "on interface, 100,", "on implementation,, 150"})
    public void fieldArgumentDefaultsDoNotAffectInterfaceValidity(String scenario, @Nullable Integer interfaceDefault,
                                                                  @Nullable Integer objectDefault) {
        var account = newInterface().name("Account").field(field("memberOf", GraphQLString)
                .argument(argumentWithDefault(interfaceDefault))).build();
        var host = newObject().name("Host").withInterface(account).field(field("memberOf", GraphQLString)
                .argument(argumentWithDefault(objectDefault))).build();

        var schema = builder(host, "Account").build();

        assertThat(schema.getObjectType("Host").getInterfaces()).containsExactly(account);
        assertThat(GraphQLArgument.<Integer>getArgumentDefaultValue(account.getFieldDefinition("memberOf").getArgument("limit")))
                .isEqualTo(interfaceDefault);
        assertThat(GraphQLArgument.<Integer>getArgumentDefaultValue(host.getFieldDefinition("memberOf").getArgument("limit")))
                .isEqualTo(objectDefault);
    }

    private static GraphQLArgument.Builder argumentWithDefault(@Nullable Integer value) {
        var argument = GraphQLArgument.newArgument().name("limit").type(GraphQLInt);
        if (value != null) {
            argument.defaultValueProgrammatic(value);
        }
        return argument;
    }

    @Test
    public void reportsMissingFieldsIncompatibleReturnTypesAndArgumentsTogether() {
        var parent = newInterface().name("Interface")
                .field(field("name", GraphQLString))
                .field(field("friends", list(GraphQLString)))
                .field(field("age", GraphQLInt))
                .field(field("address", list(GraphQLString)))
                .field(field("argField1", GraphQLString)
                        .argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLString))
                        .argument(GraphQLArgument.newArgument().name("arg2").type(GraphQLInt))
                        .argument(GraphQLArgument.newArgument().name("arg3").type(GraphQLBoolean))
                        .argument(GraphQLArgument.newArgument().name("arg4").type(GraphQLString).defaultValueProgrammatic("ABC")))
                .field(field("argField2", GraphQLString)
                        .argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLString))
                        .argument(GraphQLArgument.newArgument().name("arg2").type(GraphQLInt))
                        .argument(GraphQLArgument.newArgument().name("arg3").type(GraphQLBoolean))).build();
        var object = newObject().name("obj").withInterface(parent)
                .field(field("name", GraphQLString))
                .field(field("missing", list(GraphQLString)))
                .field(field("age", GraphQLString))
                .field(field("address", list(nonNull(GraphQLString))))
                .field(field("argField1", GraphQLString)
                        .argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLInt))
                        .argument(GraphQLArgument.newArgument().name("arg2").type(GraphQLInt))
                        .argument(GraphQLArgument.newArgument().name("arg3").type(GraphQLInt))
                        .argument(GraphQLArgument.newArgument().name("arg4").type(GraphQLString).defaultValueProgrammatic("XYZ")))
                .field(field("argField2", GraphQLString)
                        .argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLString))).build();

        var rejected = failure(builder(object, "Interface"));

        String prefix = "object type 'obj' does not implement interface 'Interface' because field ";
        assertThat(rejected).isNotNull();
        assertThat(rejected.getMessage().lines().skip(1).toList()).containsExactlyInAnyOrder(
                prefix + "'friends' is missing",
                prefix + "'age' is defined as 'String' type and not as 'Int' type",
                prefix + "'argField1' argument 'arg1' is defined differently",
                prefix + "'argField1' argument 'arg3' is defined differently",
                prefix + "'argField2' is missing argument(s): 'arg2, arg3'");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("covariantReturns")
    public void fieldReturnTypesCanNarrowWithinAnInterfaceContract(String scenario, GraphQLOutputType constraint,
                                                                  GraphQLOutputType compatible, GraphQLOutputType incompatible) {
        var declaration = newInterface().name("TestInterface").field(field("field", constraint)).build();
        var good = newObject().name("GoodImpl").withInterface(declaration).field(field("field", compatible)).build();
        var bad = newObject().name("BadImpl").withInterface(declaration).field(field("field", incompatible)).build();

        var accepted = builder(good, "TestInterface", "Person", "ActorInterface").build();
        var rejected = failure(builder(bad, "TestInterface", "Person", "ActorInterface"));

        assertThat(accepted.getObjectType("GoodImpl").getInterfaces()).containsExactly(declaration);
        assertThat(rejected).hasMessageContaining("object type 'BadImpl' does not implement interface 'TestInterface'");
    }

    private static Stream<Arguments> covariantReturns() {
        var person = newInterface().name("Person").field(field("name", GraphQLString)).build();
        var actor = newObject().name("Actor").field(field("name", GraphQLString)).withInterface(person).build();
        var actorInterface = newInterface().name("ActorInterface").field(field("name", GraphQLString)).withInterface(person).build();
        var unrelated = newObject().name("Prop").field(field("name", GraphQLString)).build();
        var director = newObject().name("Director").field(field("name", GraphQLString)).build();
        var performer = newObject().name("Performer").field(field("name", GraphQLString)).build();
        var union = GraphQLUnionType.newUnionType().name("Person").possibleTypes(performer, director).build();

        return Stream.of(
                Arguments.of("object implementing interface", person, actor, unrelated),
                Arguments.of("list of objects implementing interface", list(person), list(actor), list(unrelated)),
                Arguments.of("list of interfaces implementing interface", list(person), list(actorInterface), list(unrelated)),
                Arguments.of("member of a union", union, performer, unrelated),
                Arguments.of("non-null scalar", GraphQLString, nonNull(GraphQLString), nonNull(GraphQLInt)));
    }

    @Test
    public void permitsANonNullObjectImplementingANonNullInterfaceReturn() {
        var member = newInterface().name("TestMemberInterface").field(field("field", GraphQLString)).build();
        var memberImpl = newObject().name("TestMemberInterfaceImpl").withInterface(member).field(field("field", GraphQLString)).build();
        var parent = newInterface().name("TestInterface").field(field("field", nonNull(member))).build();
        var child = newObject().name("TestInterfaceImpl").withInterface(parent).field(field("field", nonNull(memberImpl))).build();

        var schema = builder(child, "TestInterface", "TestMemberInterface").build();

        assertThat(schema.getObjectType("TestInterfaceImpl").getInterfaces()).containsExactly(parent);
    }

    @Test
    public void allowsImplementationsToDeclareAdditionalOptionalArguments() {
        var parent = newInterface().name("Interface").field(field("argField", GraphQLString)).build();
        var object = newObject().name("Object").withInterface(parent)
                .field(field("argField", GraphQLString).argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLInt))).build();

        var schema = builder(object, "Interface").build();

        assertThat(schema.getObjectType("Object").getFieldDefinition("argField").getArgument("arg1")).isNotNull();
    }

    @Test
    public void rejectsAnImplementationMissingTheArgumentsDeclaredByItsInterface() {
        var parent = newInterface().name("Interface").field(field("argField", GraphQLString)
                .argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLInt))
                .argument(GraphQLArgument.newArgument().name("arg2").type(GraphQLInt))).build();
        var object = newObject().name("Object").withInterface(parent).field(field("argField", GraphQLString)
                .argument(GraphQLArgument.newArgument().name("argX").type(GraphQLInt))
                .argument(GraphQLArgument.newArgument().name("argZ").type(GraphQLInt))).build();

        var rejected = failure(builder(object, "Interface"));

        assertThat(rejected).hasMessage("invalid schema:\nobject type 'Object' does not implement interface 'Interface'"
                + " because field 'argField' is missing argument(s): 'arg1, arg2'");
    }

    @Test
    public void rejectsAnAdditionalRequiredArgumentOnAnInterfaceField() {
        var parent = newInterface().name("Interface").field(field("argField", GraphQLString)).build();
        var object = newObject().name("Object").withInterface(parent).field(field("argField", GraphQLString)
                .argument(GraphQLArgument.newArgument().name("arg1").type(nonNull(GraphQLInt)))).build();

        var rejected = failure(builder(object, "Interface"));

        assertThat(rejected).hasMessage("invalid schema:\nobject type 'Object' field 'argField' defines an additional"
                + " non-optional argument 'arg1' which is not allowed because field is also defined in interface 'Interface'");
    }

    @Test
    public void permitsAnImplementationToDeclareTheSameFieldsInAnotherOrder() {
        var parent = newInterface().name("Interface").field(field("argField1", GraphQLString)).field(field("argField2", GraphQLString)).build();
        var object = newObject().name("Object").withInterface(parent).field(field("argField2", GraphQLString)).field(field("argField1", GraphQLString)).build();

        var schema = builder(object, "Interface").build();

        assertThat(schema.getObjectType("Object").getInterfaces()).containsExactly(parent);
    }

    @Test
    public void rejectsAnInterfaceWithMultipleMismatchesAgainstItsParentInterface() {
        var parent = newInterface().name("Interface1")
                .field(field("field1", GraphQLString).argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLString)))
                .field(field("field2", GraphQLString))
                .field(field("field3", GraphQLString).argument(GraphQLArgument.newArgument().name("arg3").type(GraphQLString)))
                .field(field("field4", GraphQLString)).build();
        var child = newInterface().name("Interface2").withInterface(parent)
                .field(field("field1", GraphQLString).argument(GraphQLArgument.newArgument().name("arg1").type(GraphQLInt)))
                .field(field("field2", GraphQLInt))
                .field(field("field3", GraphQLString)).build();

        var rejected = failure(builder(child, "Interface1", "Interface2"));

        String prefix = "interface type 'Interface2' does not implement interface 'Interface1' because ";
        assertThat(rejected).isNotNull();
        assertThat(rejected.getMessage().lines().skip(1).toList()).containsExactly(
                prefix + "field 'field1' argument 'arg1' is defined differently",
                prefix + "field 'field2' is defined as 'Int' type and not as 'String' type",
                prefix + "field 'field3' is missing argument(s): 'arg3'",
                prefix + "field 'field4' is missing");
    }

    @Test
    public void programmaticImplementationsMustDeclareAllTransitiveInterfaces() {
        var parent = newInterface().name("Interface1").field(field("field1", GraphQLString)).build();
        var child = newInterface().name("Interface2").withInterface(parent)
                .field(field("field1", GraphQLString)).field(field("field2", GraphQLString)).build();
        var object = newObject().name("Type").withInterface(child)
                .field(field("field1", GraphQLString)).field(field("field2", GraphQLString)).build();

        var rejected = failure(builder(object, "Interface1", "Interface2"));

        assertThat(rejected).hasMessage("invalid schema:\nobject type 'Type' must implement 'Interface1' because it is implemented by 'Interface2'");
    }

    @Test
    public void reportsEveryCircularProgrammaticInterfaceRelationship() {
        var first = newInterface().name("Interface1").field(field("field1", GraphQLString))
                .withInterface(typeRef("Interface3")).withInterface(typeRef("Interface2")).build();
        var second = newInterface().name("Interface2").field(field("field1", GraphQLString))
                .withInterface(first).withInterface(typeRef("Interface3")).build();
        var third = newInterface().name("Interface3").field(field("field1", GraphQLString))
                .withInterface(first).withInterface(second).build();

        var rejected = failure(builder(third, "Interface1", "Interface2", "Interface3"));

        assertThat(rejected).isNotNull();
        assertThat(rejected.getMessage().lines().skip(1).toList()).containsExactly(
                cycle("Interface3", "Interface1"), cycle("Interface3", "Interface2"),
                cycle("Interface1", "Interface3"), cycle("Interface1", "Interface2"),
                cycle("Interface2", "Interface1"), cycle("Interface2", "Interface3"));
    }

    private static String cycle(String source, String target) {
        return "interface type '" + source + "' cannot implement '" + target + "' because that would result on a circular reference";
    }

    private static GraphQLFieldDefinition.Builder field(String name, GraphQLOutputType type) {
        return newFieldDefinition().name(name).type(type);
    }

    private static GraphQLSchema.Builder builder(GraphQLOutputType type, String... resolverNames) {
        var registry = GraphQLCodeRegistry.newCodeRegistry();
        for (String name : resolverNames) {
            registry.typeResolver(name, environment -> null);
        }
        return GraphQLSchema.newSchema().query(newObject().name("Query").field(field("find", type))).codeRegistry(registry.build());
    }

    private static @Nullable InvalidSchemaException failure(GraphQLSchema.Builder builder) {
        try {
            builder.build();
            return null;
        } catch (InvalidSchemaException failure) {
            return failure;
        }
    }
}

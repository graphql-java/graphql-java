package graphql.contract.schema;

import graphql.AssertException;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.DuplicateSchemaTypeVisitor;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.transform.FieldVisibilitySchemaTransformation;
import graphql.schema.validation.InvalidSchemaException;
import graphql.schema.validation.SchemaValidator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.introspection.Introspection.DirectiveLocation.ARGUMENT_DEFINITION;
import static graphql.introspection.Introspection.DirectiveLocation.FIELD;
import static graphql.introspection.Introspection.DirectiveLocation.FIELD_DEFINITION;
import static graphql.introspection.Introspection.DirectiveLocation.OBJECT;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLNonNull.nonNull;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class ProgrammaticSchemaValidationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/programmatic-schema-validation-documents.yaml");
    @Test
    public void fastBuilderRejectsTwoDistinctTypesWithTheSameName() {
        var first = GraphQLScalarType.newScalar(GraphQLString).name("Duplicate").build();
        var second = GraphQLScalarType.newScalar(GraphQLString).name("Duplicate").build();
        var builder = fastBuilder(GraphQLString, GraphQLCodeRegistry.newCodeRegistry());

        var rejected = failure(() -> builder.addType(first).addType(second).build());

        assertThat(rejected).isInstanceOf(AssertException.class);
    }

    @Test
    public void fastBuilderRejectsTwoDistinctDirectivesWithTheSameName() {
        var first = directive("duplicate", FIELD);
        var second = directive("duplicate", OBJECT);
        var builder = fastBuilder(GraphQLString, GraphQLCodeRegistry.newCodeRegistry());

        var rejected = failure(() -> builder.additionalDirective(first).additionalDirective(second).build());

        assertThat(rejected).isInstanceOf(AssertException.class);
    }

    @Test
    public void fastBuilderRejectsMissingDirectiveArgumentTypes() {
        var directive = GraphQLDirective.newDirective().name("bar").validLocation(FIELD)
                .argument(GraphQLArgument.newArgument().name("arg").type(typeRef("NonExistent"))).build();
        var builder = fastBuilder(GraphQLString, GraphQLCodeRegistry.newCodeRegistry());

        var rejected = failure(() -> builder.additionalDirective(directive).build());

        assertThat(rejected).isInstanceOf(AssertException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("typesContainingMissingReferences")
    public void fastBuilderRejectsMissingTypesFromFieldsAndTypeRelationships(String scenario, GraphQLOutputType type,
                                                                           GraphQLCodeRegistry.Builder registry) {
        var builder = fastBuilder(type, registry);
        if (type instanceof GraphQLObjectType object) {
            builder.addType(object);
        }
        if (type instanceof graphql.schema.GraphQLInterfaceType childInterface) {
            builder.addType(childInterface);
        }
        if (type instanceof GraphQLUnionType union) {
            builder.addType(union);
        }

        var rejected = failure(builder::build);

        assertThat(rejected).isInstanceOf(AssertException.class);
    }

    private static Stream<Arguments> typesContainingMissingReferences() {
        var object = newObject().name("MyObject").withInterface(typeRef("NonExistentInterface"))
                .field(newFieldDefinition().name("id").type(GraphQLString)).build();
        var childInterface = newInterface().name("ChildInterface").withInterface(typeRef("NonExistentInterface"))
                .field(newFieldDefinition().name("id").type(GraphQLString)).build();
        var union = GraphQLUnionType.newUnionType().name("Pet").possibleType(typeRef("NonExistentType")).build();
        return Stream.of(
                Arguments.of("object field", typeRef("NonExistent"), GraphQLCodeRegistry.newCodeRegistry()),
                Arguments.of("implemented interface", object, GraphQLCodeRegistry.newCodeRegistry()),
                Arguments.of("extended interface", childInterface, GraphQLCodeRegistry.newCodeRegistry().typeResolver("ChildInterface", env -> null)),
                Arguments.of("union member", union, GraphQLCodeRegistry.newCodeRegistry().typeResolver("Pet", env -> null)));
    }

    @Test
    public void fastBuilderWithValidationRejectsIncompleteInterfaceImplementation() {
        var node = newInterface().name("Node").field(newFieldDefinition().name("id").type(GraphQLString)).build();
        var bad = newObject().name("BadImplementor").withInterface(node)
                .field(newFieldDefinition().name("name").type(GraphQLString)).build();
        var registry = GraphQLCodeRegistry.newCodeRegistry().typeResolver("Node", env -> null);

        var rejected = failure(() -> fastBuilder(node, registry)
                .addType(node).addType(bad).withValidation(true).build());

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("field 'id' is missing");
    }

    @Test
    public void rejectsInvalidSingletonCoercionForAnSdlDirectiveListArgument() {
        String sdl = DOCUMENTS.text("rejects-invalid-singleton-coercion-for-an-sdl-directive-list-argument-schema");

        var rejected = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(rejected).isInstanceOf(SchemaProblem.class);
    }

    @SuppressWarnings("deprecation")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"legacy directive argument", "applied directive argument"})
    public void validatesProgrammaticDirectiveArguments(String scenario) {
        var arg = GraphQLArgument.newArgument().name("arg");
        var field = newFieldDefinition().name("hello").type(GraphQLString);
        if (scenario.equals("legacy directive argument")) {
            arg.type(GraphQLInt).valueProgrammatic(Map.of());
            field.argument(arg);
        } else {
            arg.type(nonNull(GraphQLInt));
        }
        var directive = GraphQLDirective.newDirective().name("cached").validLocation(ARGUMENT_DEFINITION).argument(arg).build();
        if (scenario.equals("legacy directive argument")) {
            field.withDirective(directive);
        } else {
            field.withAppliedDirective(directive.toAppliedDirective());
        }
        var schema = GraphQLSchema.newSchema().query(newObject().name("Query").field(field)).additionalDirective(directive);

        var rejected = failure(schema::build);

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("Invalid argument 'arg' for applied directive of name 'cached'");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"individual additions", "collection", "same definition twice"})
    public void standardBuilderRejectsDuplicateDirectiveDefinitions(String scenario) {
        var schema = standardBuilder(GraphQLString);
        String name = scenario.equals("same definition twice") ? "exampleDirective" : "duplicate";
        var first = directive(name, scenario.equals("same definition twice") ? FIELD_DEFINITION : FIELD);
        var second = directive(name, scenario.equals("same definition twice") ? FIELD_DEFINITION : OBJECT);

        var rejected = failure(() -> addDuplicateDirectives(schema, first, second, scenario));

        assertThat(rejected).isInstanceOf(AssertException.class)
                .hasMessage("Directive '" + name + "' already exists with a different instance");
    }

    private static GraphQLSchema addDuplicateDirectives(GraphQLSchema.Builder schema, GraphQLDirective first,
                                                        GraphQLDirective second, String scenario) {
        if (scenario.equals("collection")) {
            return schema.additionalDirectives(List.of(first, second)).build();
        }
        return schema.additionalDirective(first).additionalDirective(second).build();
    }

    @Test
    public void detectsADuplicateIntroducedOnAnIndirectSchemaTransformationPath() {
        var target = newObject().name("TargetType").field(newFieldDefinition().name("id").type(GraphQLString)).build();
        var existing = newObject().name("ExistingType").field(newFieldDefinition().name("id").type(GraphQLString)).build();
        var foo = newObject().name("Foo").field(newFieldDefinition().name("targetType").type(target)).build();
        var query = newObject().name("Query")
                .field(newFieldDefinition().name("fooIndirect").type(typeRef("Foo")))
                .field(newFieldDefinition().name("fooDirect").type(foo))
                .field(newFieldDefinition().name("existingType").type(existing));
        var schema = GraphQLSchema.newSchema().query(query).build();
        var duplicate = newObject().name("ExistingType").field(newFieldDefinition().name("differentField").type(GraphQLInt)).build();

        var rejected = failure(() -> SchemaTransformer.transformSchemaWithDeletes(schema, new DuplicateSchemaTypeVisitor(duplicate)));

        assertThat(rejected).isInstanceOf(AssertException.class)
                .hasMessageContaining("All types within a GraphQL schema must have unique names")
                .hasMessageContaining("ExistingType");
    }

    @Test
    public void rejectsAnInputTypeReferenceInAFieldOutputPosition() {
        var person = inputWithField("Person", "name");
        var schema = standardBuilder(typeRef("Person")).additionalType(person);

        var rejected = failure(schema::build);

        assertThat(rejected).isInstanceOf(ClassCastException.class);
    }

    @Test
    public void rejectsRedefinedTypesReachableFromSeparateOperationRoots() {
        var input = inputWithField("attributes", "key");
        var output = newObject().name("attributes").field(newFieldDefinition().name("value").type(GraphQLString)).build();
        var mutationType = newObject().name("systems").field(newFieldDefinition().name("attributes").type(list(input))).build();
        var queryType = newObject().name("systems").field(newFieldDefinition().name("attributes").type(list(output))).build();
        var mutation = newObject().name("Mutation").field(newFieldDefinition().name("systems").type(mutationType));
        var query = newObject().name("Query").field(newFieldDefinition().name("systems").type(queryType));

        var rejected = failure(() -> GraphQLSchema.newSchema().query(query).mutation(mutation).build());

        assertThat(rejected).isInstanceOf(AssertException.class)
                .hasMessageContaining("All types within a GraphQL schema must have unique names");
    }

    @Test
    public void visibilityTransformationCannotRemoveARequiredTransitiveInterfaceRelationship() {
        var schema = SchemaGenerator.createdMockedSchema(DOCUMENTS.text("visibility-transformation-cannot-remove-a-required-transitive-interface-relationship-schema"));
        var transformation = new FieldVisibilitySchemaTransformation(env -> true,
                env -> !env.getImplementingType().getName().equals("Item") || !env.getInterfaceType().getName().equals("Parent"));

        var rejected = failure(() -> transformation.apply(schema));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("object type 'Item' must implement 'Parent' because it is implemented by 'Child'");
    }

    @Test
    public void reportsEachRepeatedUseOfANonRepeatableDirective() {
        String sdl = DOCUMENTS.text("reports-each-repeated-use-of-a-non-repeatable-directive-schema");

        var rejected = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class);
        assertThat(rejected.getMessage().lines().skip(1).toList()).containsExactlyInAnyOrder(
                repeatError("GraphQLFieldDefinition", "fieldC"), repeatError("GraphQLFieldDefinition", "fieldD"),
                repeatError("GraphQLFieldDefinition", "fieldA"), repeatError("GraphQLEnumValueDefinition", "enumA"),
                repeatError("GraphQLInputObjectField", "inputFieldA"));
    }

    private static String repeatError(String element, String name) {
        return "The directive 'directiveA' on the '" + element + "' called '" + name
                + "' is a non repeatable directive but has been applied 2 times";
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"append", "replace"})
    public void buildsFieldsWithAppendedOrReplacedAppliedDirectives(String mode) {
        var first = directive("myDirectiveName1", FIELD_DEFINITION);
        var second = directive("myDirectiveName2", FIELD_DEFINITION);
        var field = newFieldDefinition().name("hello").type(GraphQLString).withAppliedDirectives(first.toAppliedDirective());
        if (mode.equals("replace")) {
            field.replaceAppliedDirectives(List.of(second.toAppliedDirective()));
        } else {
            field.withAppliedDirectives(second.toAppliedDirective());
        }
        var schema = GraphQLSchema.newSchema().query(newObject().name("Query").field(field))
                .additionalDirectives(List.of(first, second)).build();

        var directives = schema.getQueryType().getFieldDefinition("hello").getAppliedDirectives();

        assertThat(directives).extracting(GraphQLAppliedDirective::getName).containsExactlyElementsOf(
                mode.equals("replace") ? List.of(second.getName()) : List.of(first.getName(), second.getName()));
    }

    @Test
    public void prohibitsDeprecatingARequiredProgrammaticArgument() {
        var argument = GraphQLArgument.newArgument().name("input").type(nonNull(GraphQLString)).deprecate("Some very good reason");
        var query = newObject().name("Query").field(newFieldDefinition().name("field").type(GraphQLString).argument(argument));

        var rejected = failure(() -> GraphQLSchema.newSchema().query(query).build());

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("Required argument 'input' on field 'field' cannot be deprecated");
    }

    @Test
    public void diagnosesAnOutputTypeInsideAWrappedInputField() {
        var output = newObject().name("OutputType").field(newFieldDefinition().name("field").type(GraphQLString)).build();
        var person = newInputObject().name("Person").field(newInputObjectField().name("friend")
                .type(nonNull(list(nonNull(typeRef("OutputType")))))).build();
        var field = newFieldDefinition().name("exists").type(GraphQLString).argument(GraphQLArgument.newArgument().name("person").type(person));
        var query = newObject().name("Query").field(field);

        var rejected = failure(() -> GraphQLSchema.newSchema().query(query).additionalType(output).build());

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("The output type 'OutputType' has been used in an input type context : 'Person.friend'");
    }

    @Test
    public void diagnosesAnInputTypeInsideAWrappedOutputField() {
        var person = inputWithField("Person", "friend");
        var field = newFieldDefinition().name("outputField").type(nonNull(list(nonNull(typeRef("Person")))));
        var query = newObject().name("Query").field(field);

        var rejected = failure(() -> GraphQLSchema.newSchema().query(query).additionalType(person).build());

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("The input type 'Person' has been used in a output type context : 'Query.outputField'");
    }

    @Test
    public void rejectsAnUnbrokenProgrammaticInputObjectCycle() {
        var person = newInputObject().name("Person").field(newInputObjectField().name("friend").type(nonNull(typeRef("Person")))).build();
        var field = newFieldDefinition().name("exists").type(GraphQLString).argument(GraphQLArgument.newArgument().name("person").type(person));
        var registry = GraphQLCodeRegistry.newCodeRegistry();
        var query = newObject().name("Query").field(field).build();
        var schema = new GraphQLSchema.FastBuilder(registry, query, null, null).addType(person).build();

        var errors = new SchemaValidator().validateSchema(schema);

        assertThat(errors).singleElement().satisfies(error -> assertThat(error.getClassification().toString()).isEqualTo("UnbrokenInputCycle"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listInputCycles")
    public void allowsInputObjectCyclesBrokenByANonNullList(String scenario, String sdl, String typeName) {
        var schema = SchemaGenerator.createdMockedSchema(sdl);

        assertThat(schema.getType(typeName)).isInstanceOf(GraphQLInputObjectType.class);
    }

    private static Stream<Arguments> listInputCycles() {
        return Stream.of(
                Arguments.of("self reference", DOCUMENTS.text("list-input-cycles-schema"), "Example"),
                Arguments.of("cycle through other inputs", DOCUMENTS.text("list-input-cycles-schema-2"), "Foo"));
    }

    private static GraphQLDirective directive(String name, DirectiveLocation location) {
        return GraphQLDirective.newDirective().name(name).validLocation(location).build();
    }

    private static GraphQLInputObjectType inputWithField(String typeName, String fieldName) {
        return newInputObject().name(typeName).field(newInputObjectField().name(fieldName).type(GraphQLString)).build();
    }

    private static GraphQLSchema.FastBuilder fastBuilder(GraphQLOutputType fieldType, GraphQLCodeRegistry.Builder registry) {
        return new GraphQLSchema.FastBuilder(registry, query(fieldType), null, null);
    }

    private static GraphQLSchema.Builder standardBuilder(GraphQLOutputType fieldType) {
        return GraphQLSchema.newSchema().query(query(fieldType));
    }

    private static GraphQLObjectType query(GraphQLOutputType type) {
        return newObject().name("Query").field(newFieldDefinition().name("value").type(type)).build();
    }

    private static @Nullable RuntimeException failure(Supplier<GraphQLSchema> build) {
        try {
            build.get();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}

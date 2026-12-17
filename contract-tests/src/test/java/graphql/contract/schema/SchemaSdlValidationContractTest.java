package graphql.contract.schema;

import graphql.GraphQLError;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.DirectiveExtensionDefinition;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.idl.FastSchemaGenerator;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaTypeChecker;
import graphql.schema.idl.UnExecutableSchemaGenerator;
import graphql.schema.idl.errors.DirectiveIllegalReferenceError;
import graphql.schema.idl.errors.NotAnInputTypeError;
import graphql.schema.idl.errors.NotAnOutputTypeError;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.validation.InvalidSchemaException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaSdlValidationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-sdl-validation-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("directiveUsageCases")
    public void validatesDirectiveApplicationsInTheRegistry(String label, ContractFixture fixture) {
        var registry = new SchemaParser().parse(fixture.text("sdl"));

        var errors = new SchemaTypeChecker().checkTypeRegistry(registry.readOnly(), RuntimeWiring.MOCKED_WIRING);

        verifyErrors(errors, fixture);
    }

    private static void verifyErrors(List<GraphQLError> errors, ContractFixture fixture) {
        int count = fixture.integer("count");
        assertThat(errors).hasSize(count).allSatisfy(error -> {
            assertThat(error.getClass().getSimpleName()).isEqualTo(fixture.text("error"));
            String expected = fixture.text("message");
            if (!expected.isEmpty()) {
                assertThat(error.getMessage()).contains(expected);
            }
        });
    }

    private static Stream<Arguments> directiveUsageCases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/schema-directive-validation.yaml").rows("cases")
                .map(element -> Arguments.of("Spock " + element.text("id"), element));
    }

    @Test
    public void mergesAndRemovesDirectiveExtensions() {
        var parser = new SchemaParser();
        var base = parser.parse(DOCUMENTS.text("merges-and-removes-directive-extensions-schema"));
        var extensions = parser.parse(DOCUMENTS.text("merges-and-removes-directive-extensions-schema-2"));
        base.merge(extensions);

        var combined = base.directiveExtensions().get("target");
        assertThat(combined).hasSize(2);
        assertThat(base.readOnly().directiveExtensions()).containsEntry("target", combined);
        assertThat(base.getParseOrder().getInOrder().get(""))
                .filteredOn(DirectiveExtensionDefinition.class::isInstance).hasSize(2);

        var first = combined.get(0);
        var second = combined.get(1);
        base.remove(first);
        assertThat(base.directiveExtensions().get("target")).containsExactly(second);
        base.remove(second);
        base.remove(second);
        assertThat(base.directiveExtensions()).doesNotContainKey("target");
        base.add(second);
        base.remove("target", second);
        assertThat(base.directiveExtensions()).doesNotContainKey("target");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDirectiveDefinitionApplications")
    public void rejectsInvalidDirectiveDefinitionApplications(String scenario, String definition, String errorType) {
        String sdl = definition + DOCUMENTS.text("rejects-invalid-directive-definition-applications-schema");

        var problem = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(problem).isInstanceOfSatisfying(SchemaProblem.class,
                errors -> assertThat(errors.getErrors()).anySatisfy(error ->
                        assertThat(error.getClass().getSimpleName()).isEqualTo(errorType)));
    }

    private static Stream<Arguments> invalidDirectiveDefinitionApplications() {
        return Stream.of(
                Arguments.of("unknown directive", DOCUMENTS.text("invalid-directive-definition-applications-schema"), "DirectiveUndeclaredError"),
                Arguments.of("illegal location", DOCUMENTS.text("invalid-directive-definition-applications-schema-2"), "DirectiveIllegalLocationError"),
                Arguments.of("extension without base", DOCUMENTS.text("invalid-directive-definition-applications-schema-3"), "DirectiveExtensionMissingBaseError"),
                Arguments.of("non-repeatable application", DOCUMENTS.text("invalid-directive-definition-applications-schema-4"), "DirectiveExtensionDirectiveRedefinitionError"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cycles")
    public void identifiesDirectiveReferenceCycles(String scenario, String definition, String path) {
        String sdl = definition + DOCUMENTS.text("rejects-invalid-directive-definition-applications-schema");

        var problem = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(problem).isInstanceOfSatisfying(SchemaProblem.class, schemaProblem ->
                assertThat(schemaProblem.getErrors()).filteredOn(DirectiveIllegalReferenceError.class::isInstance)
                        .isNotEmpty().first().extracting(GraphQLError::getMessage).asString().contains(path));
    }

    private static Stream<Arguments> cycles() {
        return Stream.of(
                Arguments.of("direct self cycle", DOCUMENTS.text("cycles-schema"), "'self'"),
                Arguments.of("definition cycle", DOCUMENTS.text("cycles-schema-2"), "a -> b -> a"),
                Arguments.of("extension cycle", DOCUMENTS.text("cycles-schema-3"), "a -> b -> a"),
                Arguments.of("input type cycle", DOCUMENTS.text("cycles-schema-4"), "loop -> LoopInput"),
                Arguments.of("type-led cycle", DOCUMENTS.text("cycles-schema-5"), "b -> YInput -> XInput -> b"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fastGeneratorErrors")
    public void fastGenerationChecksSdlEvenWithValidationDisabled(String scenario, String sdl) {
        var registry = new SchemaParser().parse(sdl);
        var options = SchemaGenerator.Options.defaultOptions().withValidation(false);

        var problem = failure(() -> new FastSchemaGenerator().makeExecutableSchema(options, registry, RuntimeWiring.MOCKED_WIRING));

        assertThat(problem).isInstanceOf(SchemaProblem.class);
    }

    private static Stream<Arguments> fastGeneratorErrors() {
        return Stream.of(
                Arguments.of("missing type reference", DOCUMENTS.text("fast-generator-errors-schema")),
                Arguments.of("duplicate field definitions", DOCUMENTS.text("fast-generator-errors-schema-2")),
                Arguments.of("invalid interface implementation", DOCUMENTS.text("fast-generator-errors-schema-3")));
    }

    @Test
    public void fastGenerationValidatesNonNullInputCyclesByDefault() {
        var registry = new SchemaParser().parse(DOCUMENTS.text("fast-generation-validates-non-null-input-cycles-by-default-schema"));

        var problem = failure(() -> new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING));

        assertThat(problem).isInstanceOf(InvalidSchemaException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRoots")
    public void rejectsInvalidSchemaOperationRoots(String scenario, String sdl, String errorClass) {
        var problem = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(problem).isInstanceOfSatisfying(SchemaProblem.class,
                error -> assertThat(error.getErrors()).extracting(value -> value.getClass().getSimpleName()).first().isEqualTo(errorClass));
    }

    private static Stream<Arguments> invalidRoots() {
        return Stream.of(
                Arguments.of("missing query", DOCUMENTS.text("invalid-roots-schema"), "QueryOperationMissingError"),
                Arguments.of("missing query with extension", DOCUMENTS.text("invalid-roots-schema-2"), "QueryOperationMissingError"),
                Arguments.of("extension redefines the query", DOCUMENTS.text("invalid-roots-schema-3"), "OperationRedefinitionError"),
                Arguments.of("root type missing", DOCUMENTS.text("invalid-roots-schema-4"), "MissingTypeError"),
                Arguments.of("root type is input", DOCUMENTS.text("invalid-roots-schema-5"), "OperationTypesMustBeObjects"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validRoots")
    public void resolvesOperationRootsAcrossSchemaExtensions(String scenario, String sdl, String queryName,
                                                            @Nullable String mutationName, @Nullable String subscriptionName) {
        var schema = SchemaGenerator.createdMockedSchema(sdl);

        assertThat(schema.getQueryType().getName()).isEqualTo(queryName);
        assertThat(name(schema.getMutationType())).isEqualTo(mutationName);
        assertThat(name(schema.getSubscriptionType())).isEqualTo(subscriptionName);
    }

    private static Stream<Arguments> validRoots() {
        return Stream.of(
                Arguments.of("implicit query", DOCUMENTS.text("valid-roots-schema"), "Query", null, null),
                Arguments.of("query from extension", DOCUMENTS.text("valid-roots-schema-2"), "Foo", null, null),
                Arguments.of("all three operation types", DOCUMENTS.text("valid-roots-schema-3"), "Foo", "Mutate", "Subscribe"));
    }

    @Test
    public void sharesTheUnionMemberTypeWithAFieldUsingItDirectly() {
        var schema = SchemaGenerator.createdMockedSchema(DOCUMENTS.text("shares-the-union-member-type-with-a-field-using-it-directly-schema"));

        var unionField = schema.getQueryType().getFieldDefinition("foobar");
        var directField = schema.getQueryType().getFieldDefinition("foo");

        assertThat(unionField.getType()).isInstanceOfSatisfying(GraphQLUnionType.class, union -> {
            assertThat(union.getTypes()).extracting(GraphQLNamedSchemaElement::getName).containsExactly("Foo", "Bar");
            assertThat(union.getTypes().get(0)).isSameAs(directField.getType());
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("misusedInputAndOutputTypes")
    public void reportsTheDeclaredAndUsedLocationsOfIncompatibleTypes(String scenario, String field, String keyword,
                                                                    Class<? extends RuntimeException> errorType, String expected) {
        String sdl = (DOCUMENTS.text("reports-the-declared-and-used-locations-of-incompatible-types-schema") + field + DOCUMENTS.text("reports-the-declared-and-used-locations-of-incompatible-types-schema-2") + keyword + DOCUMENTS.text("reports-the-declared-and-used-locations-of-incompatible-types-schema-3"));

        var problem = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(problem).isInstanceOf(errorType).hasMessage(expected);
    }

    private static Stream<Arguments> misusedInputAndOutputTypes() {
        return Stream.of(
                Arguments.of("output in input position", DOCUMENTS.text("misused-input-and-output-types-field-definition"), "type",
                        NotAnInputTypeError.class,
                        "The type 'CharacterInput' [@11:13] is not an input type, but was used as an input type [@7:42]"),
                Arguments.of("input in output position", DOCUMENTS.text("misused-input-and-output-types-field-definition-2"), "input",
                        NotAnOutputTypeError.class,
                        "The type 'CharacterInput' [@11:13] is not an output type, but was used to declare the output type of a field [@7:32]"));
    }

    @Test
    public void specifiedByRequiresAUrlArgument() {
        String sdl = DOCUMENTS.text("specified-by-requires-a-url-argument-schema");

        var problem = failure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(problem).isInstanceOf(SchemaProblem.class)
                .hasMessageContaining("failed to provide a value for the non null argument 'url' on directive 'specifiedBy'");
    }

    @Test
    public void allowsRecursiveInputTypesWithFiniteDirectiveValues() {
        String recursive = DOCUMENTS.text("allows-recursive-input-types-with-finite-directive-values-schema");
        String nested = DOCUMENTS.text("allows-recursive-input-types-with-finite-directive-values-schema-2");

        var first = SchemaGenerator.createdMockedSchema(recursive);
        var second = SchemaGenerator.createdMockedSchema(nested);

        assertThat(first.getObjectType("Test").getAppliedDirective("test")).isNotNull();
        assertThat(second.getQueryType().getFieldDefinition("f").getAppliedDirective("myDirective")).isNotNull();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("indirectCycles")
    public void reportsIndirectDirectiveCyclesWhenBuildingUnexecutableSchemas(String label, String sdl, String cycle) {
        var registry = new SchemaParser().parse(sdl);

        var problem = failure(() -> UnExecutableSchemaGenerator.makeUnExecutableSchema(registry));

        assertThat(problem).isInstanceOfSatisfying(SchemaProblem.class, schemaProblem ->
                assertThat(schemaProblem.getErrors()).singleElement().isInstanceOfSatisfying(DirectiveIllegalReferenceError.class,
                        error -> assertThat(error.getMessage()).contains(cycle)));
    }

    private static Stream<Arguments> indirectCycles() {
        return Stream.of(
                Arguments.of("two directives", DOCUMENTS.text("indirect-cycles-schema"), "'foo' must not reference itself via directive cycle 'foo -> bar -> foo'"),
                Arguments.of("three directives", DOCUMENTS.text("indirect-cycles-schema-2"), "'dirA' must not reference itself via directive cycle 'dirA -> dirB -> dirC -> dirA'"));
    }

    private static @Nullable RuntimeException failure(Supplier<GraphQLSchema> build) {
        try {
            build.get();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    private static @Nullable String name(@Nullable GraphQLObjectType type) {
        return type == null ? null : type.getName();
    }
}

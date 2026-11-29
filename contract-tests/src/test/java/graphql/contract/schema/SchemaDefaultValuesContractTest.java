package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.JsonFixtureCoercing;
import graphql.execution.InputValueLimits;
import graphql.introspection.Introspection;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.Value;
import graphql.parser.Parser;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.validation.InvalidSchemaException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Spliterators;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLNonNull.nonNull;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDefaultValuesContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-default-values-documents.yaml");
    private final InputValueLimits originalLimits = InputValueLimits.getDefaultLimits();

    @AfterEach
    public void restoreInputValueLimits() {
        InputValueLimits.setDefaultLimits(originalLimits);
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("representationsAndLocations")
    public void limitsDefaultDepthAtTheSchemaBoundary(String representation, String location) {
        setDepthLimit(2);
        Object atLimit = nestedValue(representation, 2);
        Object aboveLimit = nestedValue(representation, 3);

        var accepted = schemaWithDefault(representation, location, atLimit);
        var rejected = buildFailure(() -> schemaWithDefault(representation, location, aboveLimit));

        assertThat(accepted.getQueryType()).isNotNull();
        assertThat(rejected).isInstanceOf(InvalidSchemaException.class)
                .hasMessageContaining("maximum depth of 2");
        assertThat(rejected.getMessage().lines().toList()).hasSize(2);
    }

    private static Stream<Arguments> representationsAndLocations() {
        return Stream.of("argument", "input field", "directive")
                .flatMap(location -> Stream.of("literal", "external", "internal")
                        .map(representation -> Arguments.of(representation, location)));
    }

    @Test
    public void sdlDefaultsUseTheSchemaBuildDepthLimit() {
        setDepthLimit(2);
        String prefix = DOCUMENTS.text("sdl-defaults-use-the-schema-build-depth-limit-schema");
        var accepted = SchemaGenerator.createdMockedSchema(prefix + DOCUMENTS.text("sdl-defaults-use-the-schema-build-depth-limit-query"));

        var rejected = buildFailure(() -> SchemaGenerator.createdMockedSchema(prefix + DOCUMENTS.text("sdl-defaults-use-the-schema-build-depth-limit-query-2")));

        assertThat(accepted.getQueryType()).isNotNull();
        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("maximum depth of 2");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"literal", "external"})
    public void rejectsVeryDeepDefaultsWithABoundedDiagnostic(String representation) {
        Object value = nestedValue(representation, 5_000);

        var rejected = buildFailure(() -> schemaWithDefault(representation, "input field", value));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("maximum depth of 128");
        assertThat(rejected.getMessage()).hasSizeLessThan(250);
    }

    @Test
    public void listDepthIncludesSingletonCoercionAndExcludesWrappersAndSiblings() {
        setDepthLimit(2);
        var argument = GraphQLArgument.newArgument().name("arg").type(nonNull(list(nonNull(list(GraphQLInt)))));
        var accepted = build(argument.defaultValueProgrammatic(List.of(List.of(1, 2), List.of(3, 4))).build());

        setDepthLimit(1);
        var rejected = buildFailure(() -> build(argument.defaultValueProgrammatic(List.of(1)).build()));

        assertThat(accepted.getQueryType()).isNotNull();
        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("maximum depth of 1");
    }

    @Test
    public void rejectsCyclicProgrammaticDefaultsWithABoundedDiagnostic() {
        Map<String, Object> value = new HashMap<>();
        value.put("next", value);

        var rejected = buildFailure(() -> schemaWithDefault("external", "input field", value));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("maximum depth of 128");
        assertThat(rejected.getMessage()).hasSizeLessThan(250);
    }

    @Test
    public void literalListsAndNullDefaultsUseTheSameDepthRules() {
        setDepthLimit(2);
        var argument = GraphQLArgument.newArgument().name("arg").type(list(list(GraphQLInt)))
                .defaultValueLiteral(Parser.parseValue("[[1, 2], null, [3]]"));
        var accepted = build(argument.build());

        setDepthLimit(1);
        var rejected = buildFailure(() -> build(argument.build()));
        var acceptedLiteralNull = build(argument.defaultValueLiteral(Parser.parseValue("null")).build());
        var acceptedProgrammaticNull = build(argument.defaultValueProgrammatic(null).build());

        assertThat(accepted).isNotNull();
        assertThat(rejected).isInstanceOf(InvalidSchemaException.class);
        assertThat(acceptedLiteralNull).isNotNull();
        assertThat(acceptedProgrammaticNull).isNotNull();
    }

    @Test
    public void customScalarDefaultsAreOpaqueToDepthValidation() {
        setDepthLimit(1);
        var argument = GraphQLArgument.newArgument().name("arg").type(JsonFixtureCoercing.SCALAR)
                .defaultValueProgrammatic(nestedValue("external", 5_000)).build();

        var schema = build(argument);

        assertThat(schema).isNotNull();
    }

    @Test
    public void arrayDefaultsFollowCollectionDepthRules() {
        setDepthLimit(2);
        var value = new Object[]{new int[]{1, 2}, new int[]{3}};
        var argument = GraphQLArgument.newArgument().name("arg").type(list(list(GraphQLInt)))
                .defaultValueProgrammatic(value).build();

        var schema = build(argument);

        assertThat(schema).isNotNull();
        assertThat(GraphQLArgument.<Object>getArgumentDefaultValue(argument)).isEqualTo(List.of(List.of(1, 2), List.of(3)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"iterator", "iterable", "stream"})
    public void rejectsLazyListDefaultsWithoutConsumingThem(String kind) {
        Iterator<Object> iterator = Stream.generate(() -> {
            throw new IllegalStateException("Unexpected consumption of a schema default");
        }).iterator();
        Object value = switch (kind) {
            case "iterator" -> iterator;
            case "iterable" -> (Iterable<Object>) () -> iterator;
            case "stream" -> StreamSupport.stream(Spliterators.spliteratorUnknownSize(iterator, 0), false);
            default -> throw new IllegalArgumentException(kind);
        };
        var argument = GraphQLArgument.newArgument().name("arg").type(list(GraphQLInt))
                .defaultValueProgrammatic(value).build();

        var rejected = buildFailure(() -> build(argument));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("List defaults must use collections or arrays");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidArgumentDefaults")
    public void invalidSdlArgumentDefaultsAreRejected(String value) {
        String sdl = DOCUMENTS.text("invalid-argument-default-schema").formatted(value);

        var rejected = buildFailure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("Invalid default value");
    }

    private static Stream<String> invalidArgumentDefaults() {
        return DOCUMENTS.strings("invalid-argument-defaults").stream();
    }

    @Test
    public void invalidProgrammaticScalarDefaultIsRejected() {
        var argument = GraphQLArgument.newArgument().name("arg").type(GraphQLInt).defaultValueProgrammatic(new HashMap<>()).build();

        var rejected = buildFailure(() -> build(argument));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("Invalid default value");
    }

    @Test
    public void invalidProgrammaticInputObjectDefaultIsRejected() {
        var input = GraphQLInputObjectType.newInputObject().name("Input")
                .field(GraphQLInputObjectField.newInputObjectField().name("required").type(nonNull(GraphQLString))).build();
        var argument = GraphQLArgument.newArgument().name("arg").type(input).defaultValueProgrammatic(singletonMap("required", null)).build();

        var rejected = buildFailure(() -> build(argument));

        assertThat(rejected).isInstanceOf(InvalidSchemaException.class).hasMessageContaining("Invalid default value");
    }

    @Test
    public void rejectsInvalidSdlDirectiveArgumentValues() {
        String sdl = DOCUMENTS.text("rejects-invalid-sdl-directive-argument-values-schema");

        var rejected = buildFailure(() -> SchemaGenerator.createdMockedSchema(sdl));

        assertThat(rejected).isInstanceOf(SchemaProblem.class).hasMessageContaining("an illegal value for the argument");
    }

    private static Object nestedValue(String representation, int depth) {
        if (representation.equals("literal")) {
            ObjectValue value = ObjectValue.newObjectValue().build();
            for (int i = 1; i < depth; i++) {
                value = ObjectValue.newObjectValue().objectField(ObjectField.newObjectField().name("next").value(value).build()).build();
            }
            return value;
        }
        Map<String, Object> value = Map.of();
        for (int i = 1; i < depth; i++) {
            value = Map.of("next", value);
        }
        return value;
    }

    @SuppressWarnings("deprecation")
    private static GraphQLSchema schemaWithDefault(String representation, String location, Object value) {
        var recursive = GraphQLInputObjectType.newInputObject().name("Recursive")
                .field(GraphQLInputObjectField.newInputObjectField().name("next").type(GraphQLTypeReference.typeRef("Recursive"))).build();
        var argument = GraphQLArgument.newArgument().name("arg").type(recursive);
        if (location.equals("argument")) {
            applyArgumentDefault(argument, representation, value);
        }
        if (location.equals("input field")) {
            var field = GraphQLInputObjectField.newInputObjectField().name("value").type(recursive);
            switch (representation) {
                case "literal" -> field.defaultValueLiteral((Value<?>) value);
                case "external" -> field.defaultValueProgrammatic(value);
                case "internal" -> field.defaultValue(value);
                default -> throw new IllegalArgumentException(representation);
            }
            argument.type(GraphQLInputObjectType.newInputObject().name("Holder").field(field).build());
        }
        var builder = schemaBuilder(argument.build());
        if (location.equals("directive")) {
            var directiveArgument = GraphQLArgument.newArgument().name("arg").type(recursive);
            applyArgumentDefault(directiveArgument, representation, value);
            builder.additionalDirective(GraphQLDirective.newDirective().name("example")
                    .validLocation(Introspection.DirectiveLocation.FIELD).argument(directiveArgument).build());
        }
        return builder.build();
    }

    @SuppressWarnings("deprecation")
    private static void applyArgumentDefault(GraphQLArgument.Builder argument, String representation, Object value) {
        switch (representation) {
            case "literal" -> argument.defaultValueLiteral((Value<?>) value);
            case "external" -> argument.defaultValueProgrammatic(value);
            case "internal" -> argument.defaultValue(value);
            default -> throw new IllegalArgumentException(representation);
        }
    }

    private static GraphQLSchema build(GraphQLArgument argument) {
        return schemaBuilder(argument).build();
    }

    private static GraphQLSchema.Builder schemaBuilder(GraphQLArgument argument) {
        var field = GraphQLFieldDefinition.newFieldDefinition().name("echo").type(GraphQLBoolean).argument(argument);
        return GraphQLSchema.newSchema().query(GraphQLObjectType.newObject().name("Query").field(field));
    }

    private static void setDepthLimit(int depth) {
        InputValueLimits.setDefaultLimits(InputValueLimits.DEFAULT.transform(limits -> limits.maxDepth(depth)));
    }

    private static @Nullable RuntimeException buildFailure(Supplier<GraphQLSchema> build) {
        try {
            build.get();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}

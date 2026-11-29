package graphql.contract.schema;

import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.idl.SchemaPrinter.Options;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaPrinterContractTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    public void printsTheConfiguredSchema(String label, ContractFixture fixture) {
        GraphQLSchema schema = schema(fixture);

        fixture.rows("expectations").forEach(expected -> checkPrinting(schema, expected));
    }

    public static Stream<Arguments> cases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/schema-printer-cases.yaml").rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }

    private static void checkPrinting(GraphQLSchema schema, ContractFixture expected) {
        String mode = expected.text("options");
        SchemaPrinter printer = new SchemaPrinter(options(mode));
        String actual = switch (mode) {
            case "ast-scalars-query" -> printer.print(schema.getQueryType());
            case "only-directive" -> printer.print(schema.getDirective("foo"));
            default -> printer.print(schema);
        };

        assertThat(actual).isEqualTo(expected.text("output"));
        if (mode.equals("comments")) {
            assertThat(new SchemaParser().parse(actual).types()).doesNotContainKey("Injected");
        }
    }

    private static Options options(String mode) {
        Options defaults = Options.defaultOptions();
        return switch (mode) {
            case "default", "only-directive" -> defaults;
            case "none" -> defaults.includeDirectives(false);
            case "none-schema" -> defaults.includeDirectives(false).includeSchemaDefinition(true);
            case "schema" -> defaults.includeSchemaDefinition(true);
            case "scalars" -> defaults.includeScalarTypes(true);
            case "scalars-none" -> defaults.includeScalarTypes(true).includeDirectives(false);
            case "example" -> defaults.includeDirectives("example"::equals);
            case "no-definitions" -> defaults.includeDirectiveDefinitions(false);
            case "ast-schema" -> defaults.useAstDefinitions(true).includeSchemaDefinition(true);
            case "ast-scalars", "ast-scalars-query" -> defaults.useAstDefinitions(true).includeScalarTypes(true);
            case "comments" -> defaults.descriptionsAsHashComments(true).includeDirectives(false);
            case "deprecated" -> defaults.includeDirectives("deprecated"::equals);
            case "filter" -> defaults.includeSchemaElement(element -> element instanceof GraphQLNamedSchemaElement named
                    && named.getName().contains("PrintMe"));
            case "specified" -> defaults.includeDirectives(SchemaPrinter.ExcludeGraphQLSpecifiedDirectivesPredicate);
            case "ast-comments" -> defaults.includeSchemaDefinition(true).includeAstDefinitionComments(true);
            case "without-skip" -> defaults.includeDirectiveDefinition(name -> !name.equals("skip"));
            default -> throw new IllegalArgumentException("Unknown printer options " + mode);
        };
    }

    private static GraphQLSchema schema(ContractFixture fixture) {
        String name = fixture.text("scalar");
        Map<String, GraphQLScalarType> scalars = name.isEmpty() ? Map.of() : Map.of(name, scalar(name));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring(scalars)).build();
        SchemaGenerator.Options generatorOptions = SchemaGenerator.Options.defaultOptions()
                .useCommentsAsDescriptions(!fixture.has("ignoreCommentDescriptions"));
        return new SchemaGenerator().makeExecutableSchema(generatorOptions,
                new SchemaParser().parse(fixture.text("source")), wiring);
    }

    private static GraphQLScalarType scalar(String name) {
        var scalar = GraphQLScalarType.newScalar().name(name).coercing(Scalars.GraphQLString.getCoercing());
        if (!name.equals("SomeScalar")) {
            scalar.description(name);
        }
        return scalar.build();
    }
}

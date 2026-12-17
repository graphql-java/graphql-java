package graphql.contract.misc;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ValidationCapture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.util.querygenerator.QueryGenerator;
import graphql.util.querygenerator.QueryGeneratorOptions;
import graphql.util.querygenerator.QueryGeneratorResult;
import graphql.validation.QueryComplexityLimits;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class QueryGeneratorContractTest {
    private static final ParserOptions PARSER_OPTIONS = ParserOptions.newParserOptions()
            .maxTokens(100_000).maxWhitespaceTokens(100_000).build();

    @Test
    public void defaultsToTenThousandFieldsAndUnfilteredSchema() {
        var options = QueryGeneratorOptions.newBuilder().build();

        assertThat(options.getMaxFieldCount()).isEqualTo(10_000);
        assertThat(options.getFilterFieldContainerPredicate().test(container())).isTrue();
        assertThat(options.getFilterFieldDefinitionPredicate().test(field("includeMe"))).isTrue();
    }

    @Test
    public void setsCustomFieldLimit() {
        var options = QueryGeneratorOptions.newBuilder().maxFieldCount(500).build();

        assertThat(options.getMaxFieldCount()).isEqualTo(500);
    }

    @Test
    public void rejectsNegativeFieldLimit() {
        assertIllegalArgument(() -> QueryGeneratorOptions.newBuilder().maxFieldCount(-1),
                "Max field count cannot be negative");
    }

    @Test
    public void rejectsFieldLimitAboveTenThousand() {
        assertIllegalArgument(() -> QueryGeneratorOptions.newBuilder().maxFieldCount(10_001),
                "Max field count cannot exceed 10000");
    }

    @Test
    public void setsFieldContainerFilter() {
        var options = QueryGeneratorOptions.newBuilder().filterFieldContainerPredicate(field -> false).build();

        assertThat(options.getFilterFieldContainerPredicate().test(container())).isFalse();
    }

    @Test
    public void setsFieldDefinitionFilter() {
        var options = QueryGeneratorOptions.newBuilder()
                .filterFieldDefinitionPredicate(field -> field.getName().equals("includeMe")).build();

        assertThat(options.getFilterFieldDefinitionPredicate().test(field("includeMe"))).isTrue();
        assertThat(options.getFilterFieldDefinitionPredicate().test(field("skipMe"))).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    public void generatesAndValidatesQueries(String label, ContractFixture fixture) {
        String sdl = fixture.text("schema");
        if (fixture.has("schemaFieldTemplate")) {
            sdl = sdl.replace("$queryFields", fields(fixture.integer("schemaFieldCount"), fixture.text("schemaFieldTemplate")));
        }
        var wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring(Map.of())).build();
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring);
        QueryGenerator generator = new QueryGenerator(schema, options(fixture));

        fixture.rows("generations").forEach(output -> assertGeneratedQuery(schema, generator, output));
        fixture.rows("errors").forEach(error ->
                assertIllegalArgument(() -> generate(generator, error), error.text("message")));
    }

    public static Stream<Arguments> cases() throws Exception {
        return ContractFixture.read("/graphql/contract/misc/query-generator-cases.yaml").rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }

    private static QueryGeneratorOptions options(ContractFixture fixture) {
        var builder = QueryGeneratorOptions.newBuilder();
        if (fixture.has("max")) {
            builder.maxFieldCount(fixture.integer("max"));
        }
        if (fixture.has("excludeType")) {
            builder.filterFieldContainerPredicate(type -> !type.getName().equals(fixture.text("excludeType")));
            builder.filterFieldDefinitionPredicate(field -> !field.getName().equals(fixture.text("excludeField")));
        }
        return builder.build();
    }

    private static QueryGeneratorResult generate(QueryGenerator generator, ContractFixture fixture) {
        return generator.generateQuery(fixture.text("field"), attribute(fixture, "operation"),
                attribute(fixture, "arguments"), attribute(fixture, "classifier"));
    }

    private static void assertGeneratedQuery(GraphQLSchema schema, QueryGenerator generator, ContractFixture fixture) {
        QueryGeneratorResult result = generate(generator, fixture);
        String expected = fixture.text("expected");
        if (fixture.has("resultFieldTemplate")) {
            expected = expected.replace("$resultFields", fields(fixture.integer("count"), fixture.text("resultFieldTemplate")));
        }
        assertThat(result.getQuery().trim()).isEqualTo(expected.trim());
        assertResultMetadata(result, fixture);
        validateGeneratedQuery(schema, result.getQuery());
    }

    private static void assertResultMetadata(QueryGeneratorResult result, ContractFixture fixture) {
        if (fixture.has("used")) {
            assertThat(result.getUsedType()).isEqualTo(fixture.text("used"));
        }
        if (fixture.has("count")) {
            assertThat(result.getTotalFieldCount()).isEqualTo(fixture.integer("count"));
            assertThat(result.isReachedMaxFieldCount()).isEqualTo(fixture.flag("limit"));
        }
    }

    private static void validateGeneratedQuery(GraphQLSchema schema, String query) {
        ValidationCapture validation = new ValidationCapture();
        GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(validation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput().query(query)
                .graphQLContext(context -> context.put(ParserOptions.class, PARSER_OPTIONS)
                        .put(QueryComplexityLimits.KEY, QueryComplexityLimits.NONE))
                .build();

        graphQL.execute(input);

        assertThat(validation.getErrors()).isNotNull().isEmpty();
    }

    private static @Nullable String attribute(ContractFixture row, String name) {
        String value = row.text(name);
        return value.isEmpty() ? null : value;
    }

    private static String fields(int count, String template) {
        return IntStream.rangeClosed(1, count).mapToObj(template::formatted).collect(Collectors.joining("\n"));
    }

    private static GraphQLObjectType container() {
        return GraphQLObjectType.newObject().name("Fixture").field(field("includeMe")).build();
    }

    private static GraphQLFieldDefinition field(String name) {
        return GraphQLFieldDefinition.newFieldDefinition().name(name).type(Scalars.GraphQLString).build();
    }

    private static void assertIllegalArgument(ThrowingCallable call, String message) {
        assertThat(catchThrowable(call))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }
}

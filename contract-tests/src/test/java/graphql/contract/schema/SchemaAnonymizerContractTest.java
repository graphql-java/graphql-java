package graphql.contract.schema;

import graphql.AssertException;
import graphql.Directives;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaPrinter;
import graphql.util.Anonymizer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class SchemaAnonymizerContractTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    public void anonymizesSchemaOrQuery(String label, ContractFixture fixture) {
        GraphQLSchema original = SchemaGenerator.createdMockedSchema(fixture.text("schema"));
        String query = fixture.text("query");
        Map<String, Object> variables = fixture.values("variables");
        String expectedFailure = fixture.text("error");

        if (!expectedFailure.isEmpty()) {
            Throwable failure = catchThrowable(() -> Anonymizer.anonymizeSchemaAndQueries(original, List.of(query)));
            assertThat(failure).isInstanceOf(AssertException.class).hasMessageContaining(expectedFailure);
            return;
        }

        if (query.isEmpty()) {
            checkSchema(fixture, Anonymizer.anonymizeSchema(original));
            return;
        }

        Anonymizer.AnonymizeResult actual = Anonymizer.anonymizeSchemaAndQueries(original, List.of(query), variables);

        checkSchema(fixture, actual.getSchema());
        assertThat(actual.getQueries()).containsExactly(fixture.text("expectedQuery"));
    }

    public static Stream<Arguments> cases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/anonymizer-cases.yaml").rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }

    private static void checkSchema(ContractFixture fixture, GraphQLSchema actual) {
        assertThat(actual).isNotNull();
        SchemaPrinter.Options options = switch (fixture.text("options")) {
            case "specified" -> SchemaPrinter.Options.defaultOptions()
                    .includeDirectives(SchemaPrinter.ExcludeGraphQLSpecifiedDirectivesPredicate);
            case "custom" -> SchemaPrinter.Options.defaultOptions()
                    .includeDirectives(name -> !Directives.isBuiltInDirective(name) || name.equals("deprecated"));
            default -> SchemaPrinter.Options.defaultOptions().includeDirectiveDefinitions(false);
        };
        String printed = new SchemaPrinter(options).print(actual);
        String expected = fixture.text("expectedSchema");
        String redacted = fixture.text("redacted");
        if (!expected.isEmpty()) {
            assertThat(printed).isEqualTo(expected);
        }
        if (!redacted.isEmpty()) {
            assertThat(printed).doesNotContain(redacted);
        }
    }
}

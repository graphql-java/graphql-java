package graphql.contract.schema;

import graphql.AssertException;
import graphql.ExecutionResult;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.introspection.IntrospectionResultToSchema;
import graphql.language.AstPrinter;
import graphql.language.DirectiveDefinition;
import graphql.language.Document;
import graphql.language.Node;
import graphql.language.TypeDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class IntrospectionConversionContractTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("validIntrospectionResults")
    public void printsIntrospectionDefinitions(String label, ContractFixture fixture) {
        var converter = new IntrospectionResultToSchema();

        fixture.rows("conversions").forEach(conversion -> checkConversion(converter, conversion));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidIntrospectionResults")
    public void rejectsInvalidGraphQLNames(String label, ContractFixture fixture) {
        var converter = new IntrospectionResultToSchema();

        assertThat(catchThrowable(() -> converter.createSchemaDefinition(fixture.values("input"))))
                .isInstanceOf(AssertException.class).hasMessageContaining("Name must be non-null, non-empty and match");
    }

    @Test
    public void returnsNullForAResponseWithoutData() {
        ExecutionResult response = ExecutionResult.newExecutionResult().build();

        assertThat(new IntrospectionResultToSchema().createSchemaDefinition(response)).isNull();
    }

    public static Stream<Arguments> validIntrospectionResults() throws Exception {
        return cases("valid-responses.yaml");
    }

    public static Stream<Arguments> invalidIntrospectionResults() throws Exception {
        return cases("invalid-names.yaml");
    }

    private static void checkConversion(IntrospectionResultToSchema converter, ContractFixture fixture) {
        Document document = converter.createSchemaDefinition(fixture.values("input"));

        assertThat(AstPrinter.printAst(definition(document, fixture))).isEqualTo(fixture.text("expected"));
    }

    private static Node<?> definition(Document document, ContractFixture fixture) {
        if (fixture.has("type")) {
            return document.getDefinitionsOfType(TypeDefinition.class).stream()
                    .filter(type -> type.getName().equals(fixture.text("type"))).findFirst().orElseThrow();
        }
        if (fixture.has("directive")) {
            return document.getDefinitionsOfType(DirectiveDefinition.class).stream()
                    .filter(directive -> directive.getName().equals(fixture.text("directive"))).findFirst().orElseThrow();
        }
        return document;
    }

    private static Stream<Arguments> cases(String resource) {
        return ContractFixture.read("/graphql/contract/schema/introspection/" + resource).rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }
}

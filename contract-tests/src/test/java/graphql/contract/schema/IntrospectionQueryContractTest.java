package graphql.contract.schema;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.introspection.IntrospectionQuery;
import graphql.language.AstPrinter;
import graphql.parser.Parser;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class IntrospectionQueryContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/introspection-query-documents.yaml");
    @Test
    public void generatedIntrospectionQueryMatchesTheReferenceDocument() throws Exception {
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("generated-introspection-query-matches-the-reference-document-schema"), RuntimeWiring.newRuntimeWiring().build()).build();
        String reference = DOCUMENTS.text("reference-query");

        ExecutionResult generated = graphQL.execute(IntrospectionQuery.INTROSPECTION_QUERY);
        ExecutionResult original = graphQL.execute(reference);

        assertThat(generated.getErrors()).isEmpty();
        assertThat(original.getErrors()).isEmpty();
        assertThat(generated.<Map<String, Object>>getData()).isEqualTo(original.getData());
        assertThat(AstPrinter.printAstCompact(Parser.parse(IntrospectionQuery.INTROSPECTION_QUERY)))
                .isEqualTo(AstPrinter.printAstCompact(Parser.parse(reference)));
    }
}

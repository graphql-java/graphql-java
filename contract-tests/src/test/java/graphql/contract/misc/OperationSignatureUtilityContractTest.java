package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.CoercedVariables;
import graphql.language.AstSignature;
import graphql.parser.Parser;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static graphql.language.AstPrinter.printAst;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class OperationSignatureUtilityContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/operation-signature-utility-documents.yaml");
    @Test
    public void inputSignatureTreatsAnInvalidPreCoercedObjectAsAnEmptyShape() {
        GraphQLSchema schema = ContractSchema.graphQLBuilder(DOCUMENTS.text("input-signature-treats-an-invalid-pre-coerced-object-as-an-empty-shape-schema"), RuntimeWiring.newRuntimeWiring().build()).build().getGraphQLSchema();
        var document = Parser.parse(DOCUMENTS.text("input-signature-treats-an-invalid-pre-coerced-object-as-an-empty-shape-query"));
        CoercedVariables invalid = CoercedVariables.of(Map.of("filter", "not a map"));

        var signature = new AstSignature().signatureWithInput(document, "Test", schema, invalid);

        assertThat(printAst(signature.getDocument())).isEqualTo(DOCUMENTS.text("input-signature-treats-an-invalid-pre-coerced-object-as-an-empty-shape-query-2"));
    }
}

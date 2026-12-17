package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.AstSignatureCapture;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.JsonFixtureCoercing;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.language.AstSignatureWithInputResult;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationSignatureContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/operation-signature-documents.yaml");
    private static final String FIXTURE = "/graphql/contract/execution/signatures.yaml";
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring()
            .wiringFactory(new ValidationFixtureWiring(Map.of("JSON", JsonFixtureCoercing.SCALAR))).build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("signatureCases")
    public void requestProducesTheExpectedSignature(String label, String inputSchema, ContractFixture fixture) {
        String kind = fixture.text("kind");
        boolean beforeValidation = fixture.text("phase").equals("before");
        AstSignatureCapture capture = new AstSignatureCapture(kind, beforeValidation);
        GraphQL graphQL = ContractSchema.graphQLBuilder(schema(fixture, inputSchema), WIRING).instrumentation(capture).build();
        String operationName = fixture.text("operation");
        ExecutionInput input = ExecutionInput.newExecutionInput(fixture.text("query"))
                .operationName(operationName.isEmpty() ? null : operationName)
                .variables(fixture.values("variables"))
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger()))
                .build();

        ExecutionResult result = graphQL.execute(input);

        if (fixture.flag("requestError")) {
            assertRequestError(result);
        } else {
            assertSuccessfulResult(result);
        }
        verifySignature(kind, fixture, capture);
    }

    private static void verifySignature(String kind, ContractFixture fixture, AstSignatureCapture capture) {
        if (fixture.flag("signatureError")) {
            assertThat(capture.getSignatureError()).isNotNull();
            fixture.strings("errors").forEach(message -> assertThat(capture.getSignatureError()).hasMessageContaining(message));
            return;
        }

        assertThat(capture.getSignatureError()).isNull();
        String expected = fixture.text("expected");
        if (!expected.isEmpty()) {
            List<String> documents = kind.equals("both") ? List.of(expected, expected) : List.of(expected);
            assertThat(capture.getPrinted()).containsExactlyElementsOf(documents);
        }
        List<ContractFixture> coordinateAssertions = fixture.rows("coordinates").toList();
        if (!coordinateAssertions.isEmpty()) {
            AstSignatureWithInputResult signature = capture.getInputSignature();
            assertThat(signature).isNotNull();
            coordinateAssertions.forEach(entry -> verifyCoordinates(signature, entry));
        }
        if (fixture.flag("transform")) {
            verifyTransform(capture.getInputSignature());
        }
    }

    private static void verifyCoordinates(AstSignatureWithInputResult signature, ContractFixture expectation) {
        List<String> actual = switch (expectation.text("property")) {
            case "fieldCoordinates" -> signature.getFieldCoordinates();
            case "fieldArgumentCoordinates" -> signature.getFieldArgumentCoordinates();
            case "inputObjectFieldCoordinates" -> signature.getInputObjectFieldCoordinates();
            case "usedDirectives" -> signature.getUsedDirectives();
            case "directiveArgumentCoordinates" -> signature.getDirectiveArgumentCoordinates();
            default -> throw new IllegalArgumentException("Unknown coordinate type " + expectation.text("property"));
        };
        assertThat(actual).containsExactlyElementsOf(expectation.strings("values"));
    }

    private static void verifyTransform(AstSignatureWithInputResult signature) {
        assertThat(signature).isNotNull();
        AstSignatureWithInputResult transformed = signature.transform(builder -> builder.usedDirectives(List.of("@custom")));
        assertThat(transformed.getDocument()).isSameAs(signature.getDocument());
        assertThat(transformed.getFieldCoordinates()).isEqualTo(signature.getFieldCoordinates());
        assertThat(transformed.getUsedDirectives()).containsExactly("@custom");
        assertThat(transformed.getFieldArgumentCoordinates()).isEqualTo(signature.getFieldArgumentCoordinates());
        assertThat(transformed.getDirectiveArgumentCoordinates()).isEqualTo(signature.getDirectiveArgumentCoordinates());
        assertThat(transformed.getInputObjectFieldCoordinates()).isEqualTo(signature.getInputObjectFieldCoordinates());
    }

    private static String schema(ContractFixture fixture, String inputSchema) {
        return switch (fixture.text("schema")) {
            case "multi" -> DOCUMENTS.text("schema-schema");
            case "anonymous" -> DOCUMENTS.text("schema-schema-2");
            case "required" -> inputSchema.replace(DOCUMENTS.text("schema-argument-definition"), DOCUMENTS.text("schema-argument-definition-2"))
                    .replace(DOCUMENTS.text("schema-argument-definition-3"), DOCUMENTS.text("schema-argument-definition-4"));
            case "input" -> inputSchema;
            default -> throw new IllegalArgumentException("Unknown signature fixture schema " + fixture.text("schema"));
        };
    }

    private static Stream<Arguments> signatureCases() throws Exception {
        ContractFixture fixture = ContractFixture.read(FIXTURE);
        String schema = fixture.text("inputSchema");
        return fixture.rows("cases").map(row -> arguments("Spock " + row.text("id"), schema, row));
    }
}

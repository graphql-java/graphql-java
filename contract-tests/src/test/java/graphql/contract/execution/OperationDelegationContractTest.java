package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.JsonFixtureCoercing;
import graphql.contract.helper.DelegatedVariablePolicy;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.execution.ExecutionContext;
import graphql.execution.directives.QueryDirectives;
import graphql.language.AstSorter;
import graphql.language.Document;
import graphql.language.IntValue;
import graphql.language.OperationDefinition;
import graphql.language.StringValue;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.normalized.ExecutableNormalizedOperationFactory;
import graphql.normalized.ExecutableNormalizedOperationToAstCompiler;
import graphql.normalized.ExecutableNormalizedOperationToAstCompiler.CompilerResult;
import graphql.normalized.NormalizedInputValue;
import graphql.normalized.VariablePredicate;
import graphql.normalized.nf.NormalizedDocument;
import graphql.normalized.nf.NormalizedDocumentFactory;
import graphql.normalized.nf.NormalizedField;
import graphql.normalized.nf.NormalizedOperation;
import graphql.normalized.nf.NormalizedOperationToAstCompiler;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.language.AstPrinter.printAst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationDelegationContractTest {
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring()
            .wiringFactory(new ValidationFixtureWiring(Map.of("JSON", JsonFixtureCoercing.SCALAR))).build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("delegationCases")
    public void compilesTheLiveOperationForDelegation(String label, String sdl, ContractFixture fixture, boolean defer) {
        List<ContractFixture> expectations = fixture.rows("compilations").toList();
        boolean directives = fixture.flag("directives");
        AtomicReference<List<CompilerResult>> observed = new AtomicReference<>();
        AtomicReference<ExecutableNormalizedOperation> normalized = new AtomicReference<>();
        ExecutionContextCapture capture = new ExecutionContextCapture(context -> {
            ExecutableNormalizedOperation operation = normalize(context, defer);
            normalized.set(operation);
            observed.set(expectations.stream().map(row -> compile(context, operation, row, defer, directives)).toList());
        });
        GraphQL graphQL = ContractSchema.graphQLBuilder(sdl, WIRING).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(fixture.text("query")).variables(fixture.values("variables"))
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        List<CompilerResult> compiled = observed.get();
        assertThat(compiled).hasSize(expectations.size());
        IntStream.range(0, compiled.size()).forEach(index -> verifyCompilation(compiled.get(index), expectations.get(index)));
        if (fixture.flag("verifyArguments")) {
            verifyNestedArguments(normalized.get());
        }
    }

    private static ExecutableNormalizedOperation normalize(ExecutionContext context, boolean defer) {
        var options = ExecutableNormalizedOperationFactory.Options.defaultOptions().deferSupport(defer)
                .graphQLContext(context.getGraphQLContext()).locale(context.getLocale());
        return ExecutableNormalizedOperationFactory.createExecutableNormalizedOperationWithRawVariables(
                context.getGraphQLSchema(), context.getDocument(), context.getOperationDefinition().getName(),
                context.getExecutionInput().getRawVariables(), options);
    }

    private static CompilerResult compile(ExecutionContext context, ExecutableNormalizedOperation operation,
                                          ContractFixture expectation, boolean defer, boolean directives) {
        GraphQLSchema schema = context.getGraphQLSchema();
        OperationDefinition.Operation kind = context.getOperationDefinition().getOperation();
        String configuredName = expectation.text("name");
        String name = configuredName.isEmpty() ? null : configuredName;
        VariablePredicate predicate = DelegatedVariablePolicy.from(expectation.text("variables"));
        Map<ExecutableNormalizedField, QueryDirectives> queryDirectives = directives
                ? operation.getNormalizedFieldToQueryDirectives() : Map.of();
        return defer
                ? ExecutableNormalizedOperationToAstCompiler.compileToDocumentWithDeferSupport(
                        schema, kind, name, operation.getTopLevelFields(), queryDirectives, predicate)
                : ExecutableNormalizedOperationToAstCompiler.compileToDocument(
                        schema, kind, name, operation.getTopLevelFields(), queryDirectives, predicate);
    }

    private static void verifyCompilation(CompilerResult result, ContractFixture expectation) {
        assertThat(printAst(new AstSorter().sort(result.getDocument())).strip()).isEqualTo(expectation.text("document"));
        assertThat(result.getVariables()).containsExactlyInAnyOrderEntriesOf(expectation.literalValues("expectedVariables"));
    }

    private static void verifyNestedArguments(ExecutableNormalizedOperation operation) {
        var argument = operation.getTopLevelFields().get(0).getNormalizedArguments().get("arg");
        var child = normalizedField(normalizedField(argument, "a"), "b");
        assertThat(normalizedField(child, "c").getValue()).isInstanceOfSatisfying(IntValue.class,
                integer -> assertThat(integer.getValue()).isEqualTo(java.math.BigInteger.valueOf(123)));
        assertThat(normalizedField(child, "d").getValue()).isInstanceOfSatisfying(StringValue.class,
                string -> assertThat(string.getValue()).isEqualTo("ast"));
    }

    private static NormalizedInputValue normalizedField(NormalizedInputValue parent, String field) {
        return (NormalizedInputValue) ((Map<?, ?>) parent.getValue()).get(field);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("normalizedDocuments")
    public void normalizesAndCompilesTheParsedRequest(String label, int spockId, ContractFixture fixture) {
        AtomicReference<NormalizedDocument> observed = new AtomicReference<>();
        ExecutionContextCapture capture = new ExecutionContextCapture(context -> observed.set(
                NormalizedDocumentFactory.createNormalizedDocument(context.getGraphQLSchema(), context.getDocument())));
        GraphQL graphQL = ContractSchema.graphQLBuilder(fixture.text("schema"), WIRING).instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(fixture.text("query"))
                .variables(spockId == 2618 ? Map.of("skip", false, "include", true) : Map.of())
                .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        NormalizedDocument document = observed.get();
        assertThat(document).isNotNull();
        verifyNormalizedDocument(document, graphQL.getGraphQLSchema(), spockId, fixture);
    }

    private static void verifyNormalizedDocument(NormalizedDocument document, GraphQLSchema schema, int spockId, ContractFixture fixture) {
        String expectedTree = fixture.text("expectedTree");
        if (!expectedTree.isEmpty()) {
            assertThat(normalizedDocumentOutline(document, schema)).containsExactlyElementsOf(expectedTree.lines().toList());
            return;
        }
        NormalizedOperation operation = document.getSingleNormalizedOperation();
        if (spockId == 2619) {
            NormalizedField field = operation.getRootFields().get(0).getChildren().get(1);
            assertThat(field.getName()).isEqualTo("bar");
            assertThat(field.getAstDirectives()).hasSize(2);
            return;
        }
        Document compiled = switch (spockId) {
            case 2622 -> NormalizedOperationToAstCompiler.compileToDocument(schema, schema.getQueryType(),
                    operation.getRootFields().get(0), "myOperation", OperationDefinition.Operation.QUERY).getDocument();
            case 2623 -> NormalizedOperationToAstCompiler.compileToDocument(schema, schema.getQueryType(),
                    operation.getRootFields(), "myOperation", OperationDefinition.Operation.QUERY).getDocument();
            default -> NormalizedOperationToAstCompiler.compileToDocument(schema, operation).getDocument();
        };
        assertThat(printAst(new AstSorter().sort(compiled))).isEqualTo(fixture.text("compiled"));
    }

    private static List<String> normalizedDocumentOutline(NormalizedDocument document, GraphQLSchema schema) {
        List<String> lines = new ArrayList<>();
        document.getNormalizedOperations().forEach(entry -> appendOperationOutline(
                entry.getNormalizedOperation(), entry.getAssumedSkipIncludeVariables(), schema, lines));
        return lines;
    }

    private static void appendOperationOutline(NormalizedOperation operation, Map<String, Boolean> variables,
                                               GraphQLSchema schema, List<String> lines) {
        if (variables != null) {
            String assumptions = variables.entrySet().stream().map(entry -> entry.getKey() + ":" + entry.getValue())
                    .collect(Collectors.joining(", ", "[", "]"));
            lines.add("variables: " + assumptions);
        }
        operation.getRootFields().forEach(field -> appendFieldOutline(field, schema, lines));
    }

    private static void appendFieldOutline(NormalizedField field, GraphQLSchema schema, List<String> lines) {
        String types = field.getTypes(schema).stream().map(GraphQLTypeUtil::simplePrint).distinct().collect(Collectors.joining(", "));
        lines.add("-".repeat(field.getLevel()) + field.printDetails() + ": " + types);
        field.getChildren().forEach(child -> appendFieldOutline(child, schema, lines));
    }

    private static Stream<Arguments> normalizedDocuments() throws Exception {
        ContractFixture root = ContractFixture.read("/graphql/contract/execution/normalized-documents.yaml");
        return root.rows("cases").map(row -> arguments(
                "Spock " + row.text("id"), row.integer("id"), row));
    }

    private static Stream<Arguments> delegationCases() throws Exception {
        ContractFixture root = ContractFixture.read("/graphql/contract/execution/normalized-delegation.yaml");
        return root.rows("cases").flatMap(OperationDelegationContractTest::fixtureVariants);
    }

    private static Stream<Arguments> fixtureVariants(ContractFixture fixture) {
        String sdl = fixture.text("schema");
        return fixture.rows("variants").map(variant ->
                arguments("Spock " + variant.text("id"), sdl, fixture, variant.flag("defer")));
    }
}

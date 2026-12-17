package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.SerializationError;
import graphql.analysis.MaxQueryDepthInstrumentation;
import graphql.contract.helper.ContractEpisode;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.DateTimeOperationCoercing;
import graphql.contract.helper.ExecutionFailureCoercing;
import graphql.contract.helper.OperationMapCoercing;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.MapEnumValuesProvider;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class ScalarExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/scalar-execution-documents.yaml");
    @Test
    public void customScalarLiteralsCanResolveNestedVariableReferences() {
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("MapLike").coercing(new OperationMapCoercing()).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("custom-scalar-literals-can-resolve-nested-variable-references-schema"),
                RuntimeWiring.newRuntimeWiring().scalar(scalar).type("Query", query ->
                        query.dataFetcher("field", environment -> environment.getArgument("argument"))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("custom-scalar-literals-can-resolve-nested-variable-references-query")).variables(Map.of("strVar", "strVar", "intVar", 999)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", Map.of("s", "strVar", "i", BigInteger.valueOf(666))));
    }

    @Test
    public void customScalarVariableErrorsKeepTheCoercionMessageAndExtensions() {
        GraphQL graphQL = failingScalarGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("custom-scalar-variable-errors-keep-the-coercion-message-and-extensions-query"))
                .variables(Map.of("value", "bang")).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).contains("parseValue message");
            assertThat(error.getExtensions()).isEqualTo(Map.of("parseValue", true));
        });
    }

    @Test
    public void customScalarSerializationErrorsKeepTheCoercionMessageAndExtensions() {
        GraphQL graphQL = failingScalarGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("custom-scalar-serialization-errors-keep-the-coercion-message-and-extensions-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Map<String, Object>>getData()).containsEntry("field", null);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(SerializationError.class, error -> {
            assertThat(error.getMessage()).contains("Can't serialize value (/field) : serialize message");
            assertThat(error.getExtensions()).isEqualTo(Map.of("serialize", true));
            assertThat(error.getPath()).containsExactly("field");
        });
    }

    @Test
    public void depthInstrumentationDoesNotCoerceCustomScalarVariablesAgain() {
        String timestamp = "2022-05-16T19:52:37Z";
        DateTimeOperationCoercing coercing = new DateTimeOperationCoercing();
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("DateTime").coercing(coercing).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("depth-instrumentation-does-not-coerce-custom-scalar-variables-again-schema"),
                RuntimeWiring.newRuntimeWiring().scalar(scalar).type("Query", query ->
                        query.dataFetcher("field", environment -> environment.getArgument("argument"))).build())
                .instrumentation(new MaxQueryDepthInstrumentation(7)).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("depth-instrumentation-does-not-coerce-custom-scalar-variables-again-query"))
                .variables(Map.of("date", timestamp)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", ZonedDateTime.parse(timestamp)));
        assertThat(coercing.parseCount()).isEqualTo(1);
    }

    @ParameterizedTest(name = "variable={0}")
    @ValueSource(booleans = {true, false})
    public void enumLiteralsAndVariablesReachTheFetcherAsTheirMappedValue(boolean variable) {
        GraphQL graphQL = enumGraphQL(environment -> environment.getArgument("input"));
        ExecutionInput input = variable
                ? ExecutionInput.newExecutionInput(DOCUMENTS.text("enum-literals-and-variables-reach-the-fetcher-as-their-mapped-value-query"))
                        .variables(Map.of("value", "NAME")).build()
                : ExecutionInput.newExecutionInput(DOCUMENTS.text("enum-literals-and-variables-reach-the-fetcher-as-their-mapped-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", 42));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidEnumInputs")
    public void invalidEnumInputsReturnRequestErrors(String scenario, String operation, Map<String, Object> variables) {
        AtomicInteger calls = new AtomicInteger();
        GraphQL graphQL = enumGraphQL(environment -> calls.incrementAndGet());
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getMessage()).contains("TestEnum"));
        assertThat(calls).hasValue(0);
    }

    @ParameterizedTest(name = "mapped output={0}")
    @ValueSource(booleans = {true, false})
    public void enumOutputMustMapBackToADeclaredName(boolean mapped) {
        GraphQL graphQL = enumGraphQL(environment -> 0);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("enum-output-must-map-back-to-a-declared-name-query")).root(Map.of("output", mapped ? 42 : 12)).build();

        ExecutionResult result = graphQL.execute(input);

        if (mapped) {
            assertSuccessfulData(result, Map.of("output", "NAME"));
            return;
        }
        assertThat(result.<Map<String, Object>>getData()).isEqualTo(singletonMap("output", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(SerializationError.class,
                error -> assertThat(error.getMessage()).contains("TestEnum", "12"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("episodeMappings")
    public void javaEnumAndStringValuesSerializeAsTheGraphQLEnumName(String scenario, Object inputValue,
            Map<String, Object> definitions, String expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("java-enum-and-string-values-serialize-as-the-graph-ql-enum-name-schema"),
                RuntimeWiring.newRuntimeWiring().type("Episode",
                        type -> type.enumValues(new MapEnumValuesProvider(definitions))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("java-enum-and-string-values-serialize-as-the-graph-ql-enum-name-query")).root(Map.of("episode", inputValue)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("episode", expected));
    }

    private static GraphQL failingScalarGraphQL() {
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("Custom").coercing(new ExecutionFailureCoercing()).build();
        return ContractSchema.graphQL(DOCUMENTS.text("failing-scalar-graph-ql-schema"),
                RuntimeWiring.newRuntimeWiring().scalar(scalar)
                        .type("Query", query -> query.dataFetcher("field", environment -> "bang")).build());
    }

    private static GraphQL enumGraphQL(graphql.schema.DataFetcher<?> fetcher) {
        return ContractSchema.graphQL(DOCUMENTS.text("enum-graph-ql-schema"), RuntimeWiring.newRuntimeWiring()
                .type("TestEnum", type -> type.enumValues(new MapEnumValuesProvider(Map.of("NAME", 42))))
                .type("Query", query -> query.dataFetcher("echo", fetcher)).build());
    }

    private static Stream<Arguments> invalidEnumInputs() {
        return Stream.of(
                Arguments.of("unknown variable", DOCUMENTS.text("enum-literals-and-variables-reach-the-fetcher-as-their-mapped-value-query"), Map.of("value", "UNKNOWN")),
                Arguments.of("string literal", DOCUMENTS.text("invalid-enum-inputs-query"), Map.of()),
                Arguments.of("unknown enum literal", DOCUMENTS.text("invalid-enum-inputs-query-2"), Map.of()));
    }

    private static Stream<Arguments> episodeMappings() {
        Map<String, Object> stringDefinitions = Map.of("NEWHOPE", "NEWHOPE", "EMPIRE", "EMPIRE");
        Map<String, Object> enumDefinitions = Map.of("NEWHOPE", ContractEpisode.NEWHOPE, "EMPIRE", ContractEpisode.EMPIRE);
        return Stream.of(
                Arguments.of("Java enum with string definitions", ContractEpisode.EMPIRE, stringDefinitions, "EMPIRE"),
                Arguments.of("Java enum with enum definitions", ContractEpisode.NEWHOPE, enumDefinitions, "NEWHOPE"),
                Arguments.of("string with enum definitions", "NEWHOPE", enumDefinitions, "NEWHOPE"));
    }
}

package graphql.contract.execution;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFieldFetchContext;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.DefaultContractInstrumentation;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.ExecutionMetadataCapture;
import graphql.contract.helper.FieldFetchContextProbe;
import graphql.contract.helper.NoOpLegacyFieldFetch;
import graphql.contract.helper.ReturnFieldFetchContext;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.KotlinChainedInstrumentation;
import graphql.execution.instrumentation.KotlinStatelessInstrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class InstrumentationFieldContextContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/instrumentation-field-context-documents.yaml");
    private static final String QUERY = DOCUMENTS.text("query");
    private static final Map<String, Object> DATA = Map.of("hello", "world");

    @ParameterizedTest(name = "{0}")
    @MethodSource("noOpInstrumentations")
    public void fieldFetchReusesTheCanonicalNoOpContext(String label, Instrumentation delegate) {
        FieldFetchContextProbe probe = new FieldFetchContextProbe(delegate);
        GraphQL graphQL = graphQL(probe);

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, DATA);
        assertThat(probe.getActual()).isSameAs(FieldFetchingInstrumentationContext.NOOP);
    }

    private static Stream<Arguments> noOpInstrumentations() {
        return Stream.of(arguments("Spock 1469", new DefaultContractInstrumentation()),
                arguments("Spock 1470", SimplePerformantInstrumentation.INSTANCE),
                arguments("Spock 1471", new NoOpLegacyFieldFetch()),
                arguments("Spock 1473", new ChainedInstrumentation(
                        new DefaultContractInstrumentation(), SimplePerformantInstrumentation.INSTANCE)),
                arguments("Spock 1475", new ChainedInstrumentation(
                        new DefaultContractInstrumentation(), new ReturnFieldFetchContext(null))));
    }

    @Test
    public void chainReturnsTheOnlyRealFieldFetchContextDirectly() {
        List<String> events = new ArrayList<>();
        var context = new ContractFieldFetchContext("only", events);
        var probe = new FieldFetchContextProbe(new ChainedInstrumentation(
                new DefaultContractInstrumentation(), new ReturnFieldFetchContext(context), SimplePerformantInstrumentation.INSTANCE));
        GraphQL graphQL = graphQL(probe);

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, DATA);
        assertThat(probe.getActual()).isSameAs(context);
        assertThat(events).containsExactly("only-dispatched", "only-fetched-world", "only-completed-world");
    }

    @Test
    public void chainCallsEachRealFieldFetchContextInOrder() {
        List<String> events = new ArrayList<>();
        var first = new ContractFieldFetchContext("first", events);
        var second = new ContractFieldFetchContext("second", events);
        var probe = new FieldFetchContextProbe(new ChainedInstrumentation(
                new DefaultContractInstrumentation(), new ReturnFieldFetchContext(first),
                SimplePerformantInstrumentation.INSTANCE, new ReturnFieldFetchContext(second)));
        GraphQL graphQL = graphQL(probe);

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, DATA);
        assertThat(probe.getActual()).isNotSameAs(first).isNotSameAs(second);
        assertThat(events).containsExactly("first-dispatched", "second-dispatched", "first-fetched-world",
                "second-fetched-world", "first-completed-world", "second-completed-world");
    }

    @Test
    public void kotlinStatelessInstrumentationReceivesNullFromTheEngine() {
        var instrumentation = new KotlinStatelessInstrumentation();
        GraphQL graphQL = graphQL(instrumentation);

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, DATA);
        assertThat(instrumentation.getSeenStates()).hasSize(1).allSatisfy(state -> assertThat(state).isNull());
    }

    @Test
    public void kotlinInstrumentationChainExposesTheNullableChildState() {
        var chain = new KotlinChainedInstrumentation(SimplePerformantInstrumentation.INSTANCE);
        var probe = new FieldFetchContextProbe(chain);
        GraphQL graphQL = graphQL(probe);

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, DATA);
        assertThat(probe.getActualState()).isNotNull();
        assertThat(chain.consumeChildState(probe.getActualState())).isNull();
    }

    @Test
    public void fieldFetchDefinitionDoesNotMaterializeAnEnvironment() {
        ExecutionContextCapture context = new ExecutionContextCapture();
        ExecutionMetadataCapture strategy = new ExecutionMetadataCapture();
        GraphQL graphQL = graphQL(new ChainedInstrumentation(context, strategy));
        var field = graphQL.getGraphQLSchema().getQueryType().getFieldDefinition("hello");
        AtomicInteger materializations = new AtomicInteger();

        ExecutionResult result = graphQL.execute(QUERY);
        var fetch = new InstrumentationFieldFetchParameters(context.getContext(), field, () -> {
            materializations.incrementAndGet();
            return null;
        }, strategy.getParameters(), false);

        assertSuccessfulData(result, DATA);
        assertThat(fetch.getField()).isSameAs(field);
        assertThat(materializations).hasValue(0);
    }

    @Test
    public void fieldDefinitionDoesNotMaterializeExecutionStepInfo() {
        ExecutionContextCapture context = new ExecutionContextCapture();
        GraphQL graphQL = graphQL(context);
        var field = graphQL.getGraphQLSchema().getQueryType().getFieldDefinition("hello");
        AtomicInteger materializations = new AtomicInteger();

        ExecutionResult result = graphQL.execute(QUERY);
        var parameters = new InstrumentationFieldParameters(context.getContext(), field, () -> {
            materializations.incrementAndGet();
            return null;
        });

        assertSuccessfulData(result, DATA);
        assertThat(parameters.getField()).isSameAs(field);
        assertThat(materializations).hasValue(0);
    }

    private static GraphQL graphQL(Instrumentation instrumentation) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("hello", env -> "world")).build();
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("graph-ql-schema"), wiring).instrumentation(instrumentation).build();
    }
}

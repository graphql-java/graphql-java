package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.RecordingExecutionStrategy;
import graphql.contract.helper.RequestStateCapture;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionId;
import graphql.execution.ExecutionIdProvider;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.ValueUnboxer;
import graphql.execution.preparsed.NoOpPreparsedDocumentProvider;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class RequestConfigurationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/request-configuration-documents.yaml");
    private static final String QUERY = DOCUMENTS.text("query");
    private static final String ALIASED_QUERY = DOCUMENTS.text("aliased-query");
    private static final Map<String, Object> VARIABLES = Map.of("key", "value");

    @ParameterizedTest(name = "{0}")
    @MethodSource("inputDefaults")
    @SuppressWarnings("deprecation")
    public void operationReceivesRequestDefaultsAndContext(String label, Consumer<ExecutionInput.Builder> configure,
                                                          Consumer<ExecutionInput> verify) {
        RequestStateCapture capture = new RequestStateCapture();
        GraphQL graphQL = operationGraphQL().instrumentation(capture).build();
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(QUERY);
        configure.accept(builder);
        ExecutionInput input = builder.build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(capture.getInput().getQuery()).isEqualTo(QUERY);
        verify.accept(capture.getInput());
    }

    private static Stream<Arguments> inputDefaults() {
        return Stream.of(
                configuration("Spock 106", builder -> builder.locale(null),
                        input -> assertThat(input.getLocale()).isEqualTo(Locale.getDefault())),
                configuration("Spock 107", builder -> builder.graphQLContext(Map.of("a", "b")),
                        input -> assertThat(input.getGraphQLContext().<String>get("a")).isEqualTo("b")),
                configuration("Spock 108", builder -> { },
                        input -> assertThat(input.getContext()).isSameAs(input.getGraphQLContext())),
                configuration("Spock 109", builder -> { },
                        input -> assertThat(input.getGraphQLContext()).isInstanceOf(GraphQLContext.class)),
                configuration("Spock 110", builder -> { },
                        input -> assertThat(input.getLocale()).isEqualTo(Locale.getDefault())),
                configuration("Spock 113", builder -> builder.locale(Locale.ENGLISH), input -> {
                    assertThat(input.getLocale()).isEqualTo(Locale.ENGLISH);
                    assertThat(input.getDataLoaderRegistry()).isNotNull();
                    assertThat(input.getVariables()).isEmpty();
                }));
    }

    private static Arguments configuration(String label, Consumer<ExecutionInput.Builder> configure,
                                           Consumer<ExecutionInput> verify) {
        return arguments(label, configure, verify);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("completeInputs")
    public void requestInputCopiesRetainMetadataAndCanReplaceVariables(String label, boolean changeQuery,
                                                                        boolean replaceVariables) {
        RequestStateCapture capture = new RequestStateCapture();
        GraphQL graphQL = operationGraphQL().instrumentation(capture).build();
        DataLoaderRegistry registry = new DataLoaderRegistry();
        Object root = new Object();
        ExecutionInput original = ExecutionInput.newExecutionInput(QUERY)
                .root(root).dataLoaderRegistry(registry).graphQLContext(context -> context.of("a", "b"))
                .extensions(Map.of("some", "map")).locale(Locale.GERMAN)
                .variables(replaceVariables ? Map.of() : VARIABLES).build();
        ExecutionInput input = configureInput(original, changeQuery, replaceVariables);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, changeQuery ? Map.of("response", "world") : Map.of("hello", "world"));
        ExecutionInput seen = capture.getInput();
        assertThat(seen.getQuery()).isEqualTo(changeQuery ? ALIASED_QUERY : QUERY);
        assertThat(seen.getVariables()).containsExactlyEntriesOf(VARIABLES);
        assertThat(seen.getRawVariables().toMap()).containsExactlyEntriesOf(VARIABLES);
        assertThat(seen.getGraphQLContext()).isSameAs(original.getGraphQLContext());
        assertThat(seen.getGraphQLContext().<String>get("a")).isEqualTo("b");
        assertThat(seen.getRoot()).isSameAs(root);
        assertThat(seen.getDataLoaderRegistry()).isSameAs(registry);
        assertThat(seen.getLocale()).isEqualTo(Locale.GERMAN);
        assertThat(seen.getExtensions()).containsExactlyEntriesOf(Map.of("some", "map"));
        assertThat(seen.toString()).isNotEmpty();
    }

    private static ExecutionInput configureInput(ExecutionInput original, boolean changeQuery, boolean replaceVariables) {
        if (!changeQuery) {
            return original;
        }
        return original.transform(builder -> {
            builder.query(ALIASED_QUERY);
            if (replaceVariables) {
                builder.variables(VARIABLES);
            }
        });
    }

    private static Stream<Arguments> completeInputs() {
        return Stream.of(arguments("Spock 105", false, false), arguments("Spock 111", true, false),
                arguments("Spock 112", true, true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidInputs")
    public void publicExecutionBuilderRejectsMissingRequiredRequestFields(String label,
            UnaryOperator<ExecutionInput.Builder> configure, String message) {
        GraphQL graphQL = operationGraphQL().build();
        Throwable failure = null;

        try {
            graphQL.execute(configure);
        } catch (AssertException rejected) {
            failure = rejected;
        }

        assertThat(failure).isInstanceOf(AssertException.class).hasMessageContaining(message);
    }

    private static Stream<Arguments> invalidInputs() {
        return Stream.of(
                badInput("Spock 121", builder -> builder.query(null), "query can't be null"),
                badInput("Spock 210", builder -> builder.query(QUERY).variables(null), "variables map can't be null"),
                badInput("Spock 211", builder -> builder.query(null), "query can't be null"),
                badInput("Spock 212", builder -> builder, "query can't be null"));
    }

    private static Arguments badInput(String label, UnaryOperator<ExecutionInput.Builder> configure, String message) {
        return arguments(label, configure, message);
    }

    @Test
    public void copyingGraphQLRetainsTheStrategyAndCanReplaceItsInstrumentationAndIdProvider() {
        RequestStateCapture firstCapture = new RequestStateCapture();
        RequestStateCapture secondCapture = new RequestStateCapture();
        RecordingExecutionStrategy strategy = new RecordingExecutionStrategy("chosen");
        ExecutionId firstId = ExecutionId.from("hello");
        ExecutionId secondId = ExecutionId.from("goodbye");
        GraphQL original = operationGraphQL().queryExecutionStrategy(strategy)
                .instrumentation(firstCapture).executionIdProvider((query, operation, context) -> firstId).build();
        GraphQL copied = original.transform(builder -> { });
        GraphQL modified = original.transform(builder ->
                builder.instrumentation(secondCapture).executionIdProvider((query, operation, context) -> secondId));

        ExecutionResult copyResult = copied.execute(QUERY);
        ExecutionResult modifiedResult = modified.execute(QUERY);

        assertSuccessfulData(copyResult, Map.of("value", "chosen"));
        assertSuccessfulData(modifiedResult, Map.of("value", "chosen"));
        assertThat(strategy.getContexts()).extracting(ExecutionContext::getExecutionId).containsExactly(firstId, secondId);
        assertThat(strategy.getContexts()).extracting(ExecutionContext::getInstrumentation)
                .containsExactly(firstCapture, secondCapture);
        assertThat(copied.getInstrumentation()).isSameAs(firstCapture);
        assertThat(modified.getInstrumentation()).isSameAs(secondCapture);
    }

    @Test
    public void providedInstrumentationReachesTheStrategyByIdentity() {
        RequestStateCapture instrumentation = new RequestStateCapture();
        RecordingExecutionStrategy strategy = new RecordingExecutionStrategy("chosen");
        GraphQL graphQL = operationGraphQL().queryExecutionStrategy(strategy).instrumentation(instrumentation).build();

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, Map.of("value", "chosen"));
        assertThat(strategy.getContexts()).singleElement().extracting(ExecutionContext::getInstrumentation).isSameAs(instrumentation);
    }

    @Test
    public void graphQLExposesTheDefaultExecutionComponentsItUses() {
        GraphQLSchema schema = operationGraphQL().build().getGraphQLSchema();
        RequestStateCapture instrumentation = new RequestStateCapture();
        GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build();

        ExecutionResult result = graphQL.execute(QUERY);

        assertSuccessfulData(result, Map.of("hello", "world"));
        assertThat(graphQL.getGraphQLSchema()).isSameAs(schema);
        assertThat(graphQL.getIdProvider()).isSameAs(ExecutionIdProvider.DEFAULT_EXECUTION_ID_PROVIDER);
        assertThat(graphQL.getValueUnboxer()).isSameAs(ValueUnboxer.DEFAULT);
        assertThat(graphQL.getPreparsedDocumentProvider()).isSameAs(NoOpPreparsedDocumentProvider.INSTANCE);
        assertThat(graphQL.getInstrumentation()).isSameAs(instrumentation);
        assertThat(graphQL.getQueryStrategy()).isInstanceOf(AsyncExecutionStrategy.class);
        assertThat(graphQL.getMutationStrategy()).isInstanceOf(AsyncSerialExecutionStrategy.class);
        assertThat(graphQL.getSubscriptionStrategy()).isInstanceOf(SubscriptionExecutionStrategy.class);
    }

    @Test
    public void repeatedRequestsReceiveDistinctGeneratedIds() {
        RequestStateCapture capture = new RequestStateCapture();
        GraphQL graphQL = operationGraphQL().instrumentation(capture).build();
        List<ExecutionId> ids = new ArrayList<>();
        for (int invocation = 0; invocation < 1000; invocation++) {
            ExecutionResult result = graphQL.execute(QUERY);

            assertSuccessfulData(result, Map.of("hello", "world"));
            ids.add(capture.getInput().getExecutionId());
        }

        assertThat(ids).hasSize(1000).doesNotContainNull().doesNotHaveDuplicates();
    }

    private static GraphQL.Builder operationGraphQL() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hello", environment -> "world")).build();
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-graph-ql-schema"), wiring);
    }
}

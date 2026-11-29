package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.ExecutionMetadataCapture;
import graphql.execution.CoercedVariables;
import graphql.execution.DataLoaderDispatchStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStepInfo;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.FieldValueInfo;
import graphql.execution.ResultPath;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.GraphQLTypeUtil.simplePrint;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class ExecutionMetadataContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/execution-metadata-documents.yaml");
    private static final String QUERY = DOCUMENTS.text("query");
    private static final String SDL = DOCUMENTS.text("sdl");
    private static final Map<String, Object> RESPONSE = Map.of("value", "answer");

    @ParameterizedTest(name = "{0}")
    @MethodSource("contextCopyModes")
    @SuppressWarnings("deprecation")
    public void executionContextBuildersRetainTheMetadataOfTheLiveRequest(String label, String mode,
                                                                            Map<String, Object> expected) {
        ExecutionContextCapture capture = new ExecutionContextCapture();
        GraphQL graphQL = graphQL().instrumentation(capture).build();
        ExecutionInput input = request(loaderRegistry());

        ExecutionResult result = graphQL.execute(input);
        ExecutionContext original = capture.getContext();
        CoercedVariables replacement = CoercedVariables.of(expected);
        ExecutionContext copy = copyContext(original, mode, replacement);

        assertSuccessfulData(result, RESPONSE);
        assertThat(original.getCoercedVariables().toMap()).isEqualTo(input.getVariables());
        assertThat(copy.getCoercedVariables().toMap()).isEqualTo(expected);
        verifyContextCopy(original, copy);
        assertThat(copy.getDataLoaderDispatcherStrategy()).isSameAs(mode.equals("dispatcher")
                ? DataLoaderDispatchStrategy.NO_OP : original.getDataLoaderDispatcherStrategy());
        if (mode.equals("transform")) {
            assertThat(copy.getCoercedVariables()).isSameAs(replacement);
        }
    }

    private static Stream<Arguments> contextCopyModes() {
        return Stream.of(
                arguments("Spock 1048", "transform", Map.of("var", "new")),
                arguments("Spock 1049", "legacy last", Map.of("var", "new")),
                arguments("Spock 1050", "dispatcher", Map.of("var", "initial")));
    }

    @SuppressWarnings("deprecation")
    private static ExecutionContext copyContext(ExecutionContext original, String mode, CoercedVariables replacement) {
        return switch (mode) {
            case "transform" -> original.transform(builder -> builder.coercedVariables(replacement));
            case "legacy last" -> original.transform(builder -> builder.coercedVariables(original.getCoercedVariables())
                    .variables(replacement.toMap()));
            case "dispatcher" -> original.transform(builder -> builder.dataLoaderDispatcherStrategy(DataLoaderDispatchStrategy.NO_OP));
            default -> throw new IllegalArgumentException(mode);
        };
    }

    @SuppressWarnings("deprecation")
    private static void verifyContextCopy(ExecutionContext original, ExecutionContext copy) {
        assertThat(copy.getExecutionId()).isSameAs(original.getExecutionId());
        assertThat(copy.getInstrumentation()).isSameAs(original.getInstrumentation());
        assertThat(copy.getGraphQLSchema()).isSameAs(original.getGraphQLSchema());
        assertThat(copy.getQueryStrategy()).isSameAs(original.getQueryStrategy());
        assertThat(copy.getMutationStrategy()).isSameAs(original.getMutationStrategy());
        assertThat(copy.getSubscriptionStrategy()).isSameAs(original.getSubscriptionStrategy());
        assertThat(copy.<Object>getRoot()).isSameAs(original.getRoot());
        assertThat(copy.<Object>getContext()).isSameAs(original.getContext());
        assertThat(copy.getGraphQLContext()).isSameAs(original.getGraphQLContext());
        assertThat(copy.getFragmentsByName()).containsOnlyKeys("Fields").isEqualTo(original.getFragmentsByName());
        assertThat(copy.getOperationDefinition()).isSameAs(original.getOperationDefinition());
        assertThat(copy.getDocument()).isSameAs(original.getDocument());
        assertThat(copy.getDataLoaderRegistry()).isSameAs(original.getDataLoaderRegistry());
    }

    @Test
    @Timeout(10)
    public void executionContextTakesAnErrorSnapshotOnlyWhenRead() {
        int errorCount = 200_000;
        GraphQLError bad = GraphqlErrorBuilder.newError().message("bad").build();
        AtomicReference<List<GraphQLError>> earlier = new AtomicReference<>();
        ExecutionContextCapture capture = new ExecutionContextCapture(context -> {
            IntStream.range(0, errorCount).forEach(index -> context.addError(bad));
            earlier.set(context.getErrors());
            context.addError(bad, ResultPath.rootPath().segment("late"));
        });
        GraphQL graphQL = graphQL().instrumentation(capture).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("execution-context-takes-an-error-snapshot-only-when-read-query"));

        assertThat(result.<Map<String, Object>>getData()).isEqualTo(RESPONSE);
        assertThat(earlier.get()).hasSize(errorCount);
        assertThat(capture.getContext().getErrors()).hasSize(errorCount + 1);
        assertThat(result.getErrors()).hasSize(errorCount + 1);
    }

    @Test
    public void operationStepsDistinguishTheRootFromNullableNonNullAndListFields() {
        Map<String, Object> nested = Map.of("name", "Ada");
        Map<String, Object> root = Map.of("optional", nested, "required", nested, "many", List.of(nested));
        Map<String, ExecutionStepInfo> steps = new LinkedHashMap<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("optional", environment -> rememberStep(steps, environment))
                .dataFetcher("required", environment -> rememberStep(steps, environment))
                .dataFetcher("many", environment -> rememberStep(steps, environment))).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-steps-distinguish-the-root-from-nullable-non-null-and-list-fields-schema"),
                wiring).build();

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("operation-steps-distinguish-the-root-from-nullable-non-null-and-list-fields-query")).root(root));

        assertSuccessfulData(result, root);
        ExecutionStepInfo optional = steps.get("optional");
        ExecutionStepInfo required = steps.get("required");
        ExecutionStepInfo list = steps.get("many");
        ExecutionStepInfo base = optional.getParent();
        assertThat(simplePrint(base.getUnwrappedNonNullType())).isEqualTo("Query");
        assertThat(base.hasParent()).isFalse();
        assertThat(base.getField()).isNull();
        assertThat(base.getFieldDefinition()).isNull();
        assertStep(optional, "optional", "Item", base);
        assertStep(required, "required", "Item", base);
        assertStep(list, "many", "[Item]", base);
        assertThat(optional.isNonNullType()).isFalse();
        assertThat(required.isNonNullType()).isTrue();
        assertThat(list.isListType()).isTrue();
    }

    @Test
    public void operationStepCanMorphAnAbstractTypeAndRetainItsNonNullWrapper() {
        AtomicReference<ExecutionStepInfo> seen = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Node", type -> type
                        .typeResolver(environment -> environment.getSchema().getObjectType("Item")))
                .type("Query", type -> type.dataFetcher("node", environment -> {
                    seen.set(environment.getExecutionStepInfo());
                    return Map.of("name", "Ada");
                })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(
                DOCUMENTS.text("operation-step-can-morph-an-abstract-type-and-retain-its-non-null-wrapper-schema"),
                wiring).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("operation-step-can-morph-an-abstract-type-and-retain-its-non-null-wrapper-query"));
        ExecutionStepInfo original = seen.get();
        ExecutionStepInfo morphed = original.changeTypeWithPreservedNonNull(graphQL.getGraphQLSchema().getObjectType("Item"));

        assertSuccessfulData(result, Map.of("node", Map.of("name", "Ada")));
        assertThat(simplePrint(original.getType())).isEqualTo("Node!");
        assertThat(simplePrint(morphed.getType())).isEqualTo("Item!");
        assertThat(morphed.getParent()).isSameAs(original.getParent());
    }

    @Test
    public void nestedOutputWrappersUnwrapFromTheLeafToTheOuterList() {
        Map<String, Object> root = Map.of("matrix", List.of(List.of("value")));
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("nested-output-wrappers-unwrap-from-the-leaf-to-the-outer-list-schema"), RuntimeWiring.newRuntimeWiring().build()).build();

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("nested-output-wrappers-unwrap-from-the-leaf-to-the-outer-list-query")).root(root));

        assertSuccessfulData(result, root);
        var stack = GraphQLTypeUtil.unwrapType(graphQL.getGraphQLSchema().getQueryType().getFieldDefinition("matrix").getType());
        assertThat(stack.pop()).isSameAs(GraphQLString);
        assertThat(stack.pop()).isInstanceOf(GraphQLNonNull.class);
        assertThat(stack.pop()).isInstanceOf(GraphQLList.class);
        assertThat(stack.pop()).isInstanceOf(GraphQLNonNull.class);
        assertThat(stack.pop()).isInstanceOf(GraphQLList.class);
        assertThat(stack).isEmpty();
    }

    @Test
    public void transformingAFieldStepKeepsItsObjectType() {
        AtomicReference<ExecutionStepInfo> seen = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("value", environment -> {
            seen.set(environment.getExecutionStepInfo());
            return "answer";
        })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(SDL, wiring).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("execution-context-takes-an-error-snapshot-only-when-read-query"));
        ExecutionStepInfo original = seen.get();
        ExecutionStepInfo copy = original.transform(builder -> { });

        assertSuccessfulData(result, RESPONSE);
        assertThat(original.getObjectType()).isSameAs(graphQL.getGraphQLSchema().getQueryType());
        assertThat(copy.getObjectType()).isSameAs(original.getObjectType());
    }

    @Test
    public void strategyParametersCanReplaceSourceAndLocalContextAndRetainFieldState() {
        ExecutionMetadataCapture instrumentation = new ExecutionMetadataCapture();
        GraphQL graphQL = graphQL().instrumentation(instrumentation).build();

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("execution-context-takes-an-error-snapshot-only-when-read-query")).root(new Object()).localContext("local"));
        ExecutionStrategyParameters parameters = instrumentation.getParameters();
        ExecutionStrategyParameters changed = parameters.transform(builder -> builder.source(123).localContext("newLocalContext"));

        assertSuccessfulData(result, RESPONSE);
        assertThat(changed.getExecutionStepInfo()).isSameAs(parameters.getExecutionStepInfo());
        assertThat(changed.getFields()).isSameAs(parameters.getFields());
        assertThat(changed.<Object>getSource()).isEqualTo(123).isNotSameAs(parameters.getSource());
        assertThat(changed.<Object>getLocalContext()).isEqualTo("newLocalContext");
    }

    @Test
    public void scalarFieldCompletionHasAValueAndNoChildFieldValues() {
        ExecutionMetadataCapture instrumentation = new ExecutionMetadataCapture();
        GraphQL graphQL = graphQL().instrumentation(instrumentation).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("execution-context-takes-an-error-snapshot-only-when-read-query"));

        assertSuccessfulData(result, RESPONSE);
        assertThat(instrumentation.getFields()).singleElement().satisfies(info -> {
            assertThat(info.getFieldValueInfos()).isEmpty();
            assertThat(info.getFieldValueFuture().join()).isEqualTo("answer");
            assertThat(info.getCompleteValueType()).isEqualTo(FieldValueInfo.CompleteValueType.SCALAR);
        });
    }

    private static void assertStep(ExecutionStepInfo step, String field, String unwrapped, ExecutionStepInfo parent) {
        assertThat(step.hasParent()).isTrue();
        assertThat(step.getParent()).isSameAs(parent);
        assertThat(step.getField().getName()).isEqualTo(field);
        assertThat(step.getFieldDefinition().getName()).isEqualTo(field);
        assertThat(simplePrint(step.getUnwrappedNonNullType())).isEqualTo(unwrapped);
    }

    private static Object rememberStep(Map<String, ExecutionStepInfo> steps, DataFetchingEnvironment environment) {
        steps.put(environment.getFieldDefinition().getName(), environment.getExecutionStepInfo());
        return environment.<Map<String, Object>>getSource().get(environment.getFieldDefinition().getName());
    }

    private static ExecutionInput request(DataLoaderRegistry registry) {
        return ExecutionInput.newExecutionInput(QUERY).operationName("Run").variables(Map.of("var", "initial"))
                .dataLoaderRegistry(registry).root(new Object()).context("legacy").locale(Locale.CANADA).build();
    }

    private static DataLoaderRegistry loaderRegistry() {
        var loader = DataLoaderFactory.<String, String>newDataLoader(CompletableFuture::completedFuture);
        return new DataLoaderRegistry().register("dataLoader", loader);
    }

    private static GraphQL.Builder graphQL() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("value", env -> "answer")).build();
        return ContractSchema.graphQLBuilder(SDL, wiring);
    }
}

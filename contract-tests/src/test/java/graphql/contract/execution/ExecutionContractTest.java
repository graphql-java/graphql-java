package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.TypeMismatchError;
import graphql.contract.helper.BatchingQueryStrategy;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.FieldFetchAbortInstrumentation;
import graphql.contract.helper.ObjectCompletionStrategy;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.FieldValuesInstrumentation;
import graphql.contract.helper.NestedBatchFixture;
import graphql.contract.helper.RecordingExecutionStrategy;
import graphql.contract.helper.ReplaceQueryStrategyInstrumentation;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.ExecutionStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionId;
import graphql.execution.ExecutionStepInfo;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.execution.ValuesResolver;
import graphql.execution.conditional.ConditionalNodeDecision;
import graphql.execution.conditional.ConditionalNodeDecisionEnvironment;
import graphql.language.Directive;
import graphql.language.Field;
import graphql.language.OperationDefinition;
import graphql.language.StringValue;
import graphql.execution.DataFetcherResult;
import graphql.execution.UnknownOperationException;
import graphql.relay.InvalidCursorException;
import graphql.relay.SimpleListConnection;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLNamedType;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class ExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/execution-documents.yaml");

    private static final String CONNECTION_SCHEMA = DOCUMENTS.text("connection-schema");

    private static final String SHOP_SCHEMA = DOCUMENTS.text("shop-schema");

    private static final String COMPANY_SCHEMA = DOCUMENTS.text("company-schema");

    private static final String OPERATION_DIRECTIVE_SCHEMA = DOCUMENTS.text("operation-directive-schema");

    // Operation execution

    @ParameterizedTest(name = "async={0}")
    @ValueSource(booleans = {false, true})
    public void executesNamedQueryWithVariable(boolean async) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("greeting",
                        environment -> "Hello, " + environment.getArgument("name")))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("executes-named-query-with-variable-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("executes-named-query-with-variable-query"))
                .operationName("Greet")
                .variables(Map.of("name", "Ada"))
                .build();

        ExecutionResult result = async
                ? graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join()
                : graphQL.execute(input);

        assertSuccessfulData(result, Map.of("greeting", "Hello, Ada"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"query", "mutation", "subscription"})
    public void operationKindSelectsItsConfiguredExecutionStrategy(String operation) {
        RecordingExecutionStrategy query = new RecordingExecutionStrategy("query");
        RecordingExecutionStrategy mutation = new RecordingExecutionStrategy("mutation");
        RecordingExecutionStrategy subscription = new RecordingExecutionStrategy("subscription");
        Map<String, RecordingExecutionStrategy> strategies = Map.of(
                "query", query, "mutation", mutation, "subscription", subscription);
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("operation-kind-selects-its-configured-execution-strategy-schema"), RuntimeWiring.newRuntimeWiring().build())
                .queryExecutionStrategy(query).mutationExecutionStrategy(mutation).subscriptionExecutionStrategy(subscription)
                .build();
        ExecutionInput input = ExecutionInput.newExecutionInput(operation + DOCUMENTS.text("operation-kind-selects-its-configured-execution-strategy-query")).build();
        RecordingExecutionStrategy selected = strategies.get(operation);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("value", operation));
        assertThat(selected.getContexts()).singleElement().satisfies(context -> {
            assertThat(context.isQueryOperation()).isEqualTo("query".equals(operation));
            assertThat(context.isMutationOperation()).isEqualTo("mutation".equals(operation));
            assertThat(context.isSubscriptionOperation()).isEqualTo("subscription".equals(operation));
        });
        strategies.values().stream().filter(strategy -> strategy != selected)
                .forEach(strategy -> assertThat(strategy.getContexts()).isEmpty());
    }

    @Test
    public void instrumentationCanReplaceTheQueryExecutionStrategy() {
        RecordingExecutionStrategy original = new RecordingExecutionStrategy("original");
        RecordingExecutionStrategy replacement = new RecordingExecutionStrategy("replacement");
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-schema"), RuntimeWiring.newRuntimeWiring().build())
                .queryExecutionStrategy(original).instrumentation(new ReplaceQueryStrategyInstrumentation(replacement)).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("value", "replacement"));
        assertThat(original.getContexts()).isEmpty();
        assertThat(replacement.getContexts()).hasSize(1);
    }

    @Test
    public void operationReceivesAnExecutionIdByDefault() {
        AtomicReference<ExecutionId> executionId = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("value", environment -> {
            executionId.set(environment.getExecutionId());
            return "ok";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("value", "ok"));
        assertThat(executionId.get()).isNotNull();
    }

    @Test
    public void executionIdProviderIsInvokedForEveryOperation() {
        AtomicInteger nextId = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query ->
                query.dataFetcher("value", environment -> environment.getExecutionId().toString())).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-schema"), wiring)
                .executionIdProvider((query, operationName, context) -> ExecutionId.from(Integer.toString(nextId.incrementAndGet())))
                .build();
        ExecutionInput first = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();
        ExecutionInput second = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();

        ExecutionResult result1 = graphQL.execute(first);
        ExecutionResult result2 = graphQL.execute(second);

        assertSuccessfulData(result1, Map.of("value", "1"));
        assertSuccessfulData(result2, Map.of("value", "2"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("equivalentStrategies")
    public void queryStrategiesReturnTheSameNestedAndAliasedValues(String strategyName, ExecutionStrategy strategy) {
        Map<String, String> luke = Map.of("name", "Luke Skywalker");
        Map<String, String> leia = Map.of("name", "Leia Organa");
        Map<String, Map<String, String>> humans = Map.of("1000", luke, "1003", leia);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type
                        .dataFetcher("hero", environment -> Map.of("id", "2001", "name", "R2-D2",
                                "friends", List.of(luke, Map.of("name", "Han Solo"), leia)))
                        .dataFetcher("human", environment -> humans.get(environment.<String>getArgument("id"))))
                .build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("query-strategies-return-the-same-nested-and-aliased-values-schema"), wiring).queryExecutionStrategy(strategy).build();
        ExecutionInput heroName = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-strategies-return-the-same-nested-and-aliased-values-query")).build();
        ExecutionInput heroFriends = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-strategies-return-the-same-nested-and-aliased-values-query-2")).build();
        ExecutionInput human = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-strategies-return-the-same-nested-and-aliased-values-query-3")).build();
        ExecutionInput aliases = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-strategies-return-the-same-nested-and-aliased-values-query-4")).build();

        ExecutionResult nameResult = graphQL.execute(heroName);
        ExecutionResult friendsResult = graphQL.execute(heroFriends);
        ExecutionResult humanResult = graphQL.execute(human);
        ExecutionResult aliasResult = graphQL.execute(aliases);

        assertSuccessfulData(nameResult, Map.of("hero", Map.of("name", "R2-D2")));
        assertSuccessfulData(friendsResult, Map.of("hero", Map.of("id", "2001", "name", "R2-D2",
                "friends", List.of(luke, Map.of("name", "Han Solo"), leia))));
        assertSuccessfulData(humanResult, Map.of("human", luke));
        assertSuccessfulData(aliasResult, Map.of("luke", luke, "leia", leia));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void bothQueryStrategiesPreserveValidationErrorsRaisedDuringFetching(boolean serial) {
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-schema"), RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(new FieldFetchAbortInstrumentation()).queryExecutionStrategy(executionStrategy(serial)).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.UnknownType);
            assertThat(error.getMessage()).contains("Unknown type encountered");
        });
    }

    @Test
    public void mutationCompletesNestedObjectsUsingTheQueryStrategy() {
        ObjectCompletionStrategy queryStrategy = new ObjectCompletionStrategy();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("mutation-completes-nested-objects-using-the-query-strategy-schema"), RuntimeWiring.newRuntimeWiring().build()).queryExecutionStrategy(queryStrategy)
                .mutationExecutionStrategy(new AsyncSerialExecutionStrategy()).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("mutation-completes-nested-objects-using-the-query-strategy-query"))
                .root(Map.of("update", Map.of("name", "source"))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("update", Map.of("name", "from query strategy")));
        assertThat(queryStrategy.getInvocations()).isEqualTo(1);
        assertThat(queryStrategy.getFields()).containsExactly("name");
    }

    // Selection and abstract types

    @ParameterizedTest(name = "[{index}] show={0}")
    @ValueSource(booleans = {false, true})
    public void mergesRepeatedFieldsAndAppliesConditionsAtEachSelection(boolean show) {
        AtomicInteger nameFetches = new AtomicInteger();
        String sdl = DOCUMENTS.text("merges-repeated-fields-and-applies-conditions-at-each-selection-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Dog", dog -> dog.dataFetcher("name", environment -> {
                    nameFetches.incrementAndGet();
                    return "Fido";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        String query = DOCUMENTS.text("merges-repeated-fields-and-applies-conditions-at-each-selection-query");
        ExecutionInput input = ExecutionInput.newExecutionInput(query)
                .variables(Map.of("show", show))
                .root(Map.of("dog", Map.of("id", "1")))
                .build();
        Map<String, String> expected = show ? Map.of("name", "Fido", "alternate", "Fido")
                : Map.of("name", "Fido", "id", "1");

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("dog", expected));
        assertThat(nameFetches.get()).isEqualTo(show ? 2 : 1);
    }

    @Test
    public void runtimeTypeDeterminesTheFieldsSelectedByInterfaceAndUnionFragments() {
        String sdl = DOCUMENTS.text("runtime-type-determines-the-fields-selected-by-interface-and-union-fragments-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Pet", type -> type.typeResolver(environment -> {
                    Map<String, Object> value = environment.getObject();
                    return environment.getSchema().getObjectType((String) value.get("kind"));
                }))
                .type("Animal", type -> type.typeResolver(environment -> {
                    Map<String, Object> value = environment.getObject();
                    return environment.getSchema().getObjectType((String) value.get("kind"));
                }))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        Map<String, Object> dog = Map.of("kind", "Dog", "name", "Fido", "bark", true);
        Map<String, Object> cat = Map.of("kind", "Cat", "name", "Cleo", "meow", false);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("runtime-type-determines-the-fields-selected-by-interface-and-union-fragments-query")).root(Map.of("pet", dog, "search", List.of(dog, cat))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("pet", Map.of("__typename", "Dog", "name", "Fido", "bark", true),
                "search", List.of(Map.of("__typename", "Dog", "bark", true),
                        Map.of("__typename", "Cat", "meow", false))));
    }

    // Applied directives

    @Test
    public void fieldFetchersSeeOrderedResolvedDirectivesForTheirOwnSelection() {
        String sdl = DOCUMENTS.text("field-fetchers-see-ordered-resolved-directives-for-their-own-selection-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("tags", environment -> environment.getQueryDirectives()
                        .getImmediateAppliedDirective("tag").stream()
                        .map(directive -> directive.getArgument("label").<String>getValue()).toList()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-fetchers-see-ordered-resolved-directives-for-their-own-selection-query")).variables(Map.of("tag", "variable")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("tagged", List.of("variable", "default"), "other", List.of("other"), "none", List.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("builtInConditions")
    public void builtInDirectivesControlFieldInclusion(String scenario, String directive, boolean include) {
        GraphQL graphQL = ContractSchema.graphQL(
                DOCUMENTS.text("built-in-directives-control-field-inclusion-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("built-in-directives-control-field-inclusion-query") + directive + DOCUMENTS.text("built-in-directives-control-field-inclusion-query-2"))
                .root(Map.of("always", "a", "selection", "b")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, include ? Map.of("always", "a", "selection", "b") : Map.of("always", "a"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("customConditions")
    public void customConditionReceivesVariablesSchemaAndContext(String scenario, String operation,
                                                                Map<String, Object> variables, Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("custom-condition-receives-variables-schema-and-context-schema"), RuntimeWiring.newRuntimeWiring().build());
        List<ConditionalNodeDecisionEnvironment> calls = new ArrayList<>();
        ConditionalNodeDecision decision = environment -> {
            calls.add(environment);
            return isFlagEnabled(environment);
        };
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables)
                .root(Map.of("always", "a", "selection", "b", "pet", Map.of("name", "Fido", "snack", "bone")))
                .graphQLContext(context -> context.put(ConditionalNodeDecision.class, decision).put("marker", true)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
        assertThat(calls).anySatisfy(environment -> {
            assertThat(environment.getDirectivesContainer()).isInstanceOf(Field.class);
            assertThat(environment.getDirectives()).extracting(Directive::getName).contains("featureFlag");
            assertThat(environment.getVariables().toMap()).isEqualTo(variables);
            assertThat(environment.getGraphQlSchema()).isSameAs(graphQL.getGraphQLSchema());
            assertThat(environment.getGraphQLContext().<Boolean>get("marker")).isTrue();
        });
    }

    @Test
    public void executionContextResolvesDirectivesForEveryOperationInTheDocument() {
        ExecutionContextCapture capture = new ExecutionContextCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(OPERATION_DIRECTIVE_SCHEMA, RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-context-resolves-directives-for-every-operation-in-the-document-query")).operationName("q1").root(Map.of("f", "ok")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        Map<String, List<String>> directives = new LinkedHashMap<>();
        capture.getContext().getAllOperationDirectives().forEach((operation, applied) ->
                directives.put(operation.getName(), applied.stream().map(QueryAppliedDirective::getName).toList()));
        assertThat(directives).isEqualTo(Map.of("q1", List.of("foo"), "q2", List.of("bar"),
                "m1", List.of("baz", "baz"), "s1", List.of("timeout")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("directiveArgumentExamples")
    public void operationContextResolvesProvidedAndDefaultDirectiveArguments(String scenario, String timeout, int value) {
        ExecutionContextCapture capture = new ExecutionContextCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(OPERATION_DIRECTIVE_SCHEMA, RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-context-resolves-provided-and-default-directive-arguments-query") + timeout + DOCUMENTS.text("operation-context-resolves-provided-and-default-directive-arguments-query-2"))
                .root(Map.of("f", "ok")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        Map<String, ? extends List<QueryAppliedDirective>> applied = capture.getContext().getOperationDirectives();
        assertThat(applied).containsOnlyKeys("timeout", "foo", "bar");
        assertTimeout(applied.get("timeout"), value);
    }

    @Test
    public void normalizedAndExecutedOperationRetainTheSameAppliedDirectives() {
        ExecutionContextCapture capture = new ExecutionContextCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(OPERATION_DIRECTIVE_SCHEMA, RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("normalized-and-executed-operation-retain-the-same-applied-directives-query")).operationName("q1").root(Map.of("f", "ok")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        ExecutionContext context = capture.getContext();
        Map<String, ? extends List<QueryAppliedDirective>> applied = context.getOperationDirectives();
        assertThat(applied).containsOnlyKeys("timeout", "foo", "bar", "baz");
        assertTimeout(applied.get("timeout"), 100);
        assertThat(applied.get("foo")).hasSize(1);
        assertThat(applied.get("bar")).hasSize(1);
        assertThat(applied.get("baz")).hasSize(2);
        Map<String, ? extends List<QueryAppliedDirective>> normalized = context.getNormalizedQueryTree().get().getOperationDirectives();
        assertThat(normalized).containsOnlyKeys("timeout", "foo", "bar", "baz");
        assertTimeout(normalized.get("timeout"), 100);
        assertThat(normalized.get("foo")).hasSize(1);
        assertThat(normalized.get("bar")).hasSize(1);
        assertThat(normalized.get("baz")).hasSize(2);
        assertThat(context.getAllOperationDirectives()).hasSize(2);
        assertThat(context.getAllOperationDirectives().get(context.getOperationDefinition()))
                .extracting(QueryAppliedDirective::getName).containsExactly("timeout", "foo", "bar", "baz", "baz");
    }

    @Test
    public void fetcherSeesDirectiveOnAnOperationVariableDefinition() {
        AtomicReference<OperationDefinition> operation = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("f", environment -> {
            operation.set(environment.getOperationDefinition());
            return environment.getArgument("fieldArg");
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("fetcher-sees-directive-on-an-operation-variable-definition-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-sees-directive-on-an-operation-variable-definition-query")).variables(Map.of("arg", "field argument")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "field argument"));
        assertThat(operation.get().getVariableDefinitions()).singleElement().satisfies(variable -> {
            assertThat(variable.getName()).isEqualTo("arg");
            assertThat(variable.getDirectives()).singleElement().satisfies(directive -> {
                assertThat(directive.getName()).isEqualTo("variableDirective");
                assertThat(directive.getArgument("dirArg").getValue()).isInstanceOfSatisfying(
                        StringValue.class, value -> assertThat(value.getValue()).isEqualTo("directive_arg_value"));
            });
        });
    }

    @Test
    public void dataFetchingEnvironmentRetainsRequestAndFieldMetadata() {
        AtomicReference<DataFetchingEnvironment> captured = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Child", type -> type.dataFetcher("someField", environment -> {
            captured.set(environment);
            return environment.getArgument("arg1");
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("data-fetching-environment-retains-request-and-field-metadata-schema"), wiring);
        String source = "source";
        Map<String, Object> root = Map.of("child", source);
        ExecutionId executionId = ExecutionId.from("executionId123");
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("data-fetching-environment-retains-request-and-field-metadata-query"))
                .root(root).executionId(executionId).graphQLContext(context -> context.put("key", "context")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("child", Map.of("test", "argVal")));
        DataFetchingEnvironment environment = captured.get();
        assertThat(environment.getGraphQLSchema()).isSameAs(graphQL.getGraphQLSchema());
        assertThat(environment.getFieldDefinition()).isSameAs(graphQL.getGraphQLSchema().getObjectType("Child").getFieldDefinition("someField"));
        assertThat(environment.getGraphQlContext().<String>get("key")).isEqualTo("context");
        assertThat(environment.<Object>getSource()).isSameAs(source);
        assertThat(environment.<Object>getRoot()).isSameAs(root);
        assertThat(environment.getMergedField().getFields()).singleElement().satisfies(field -> {
            assertThat(field.getName()).isEqualTo("someField");
            assertThat(field.getAlias()).isEqualTo("test");
        });
        assertThat(environment.getParentType()).isSameAs(graphQL.getGraphQLSchema().getObjectType("Child"));
        assertThat(environment.getArguments()).isEqualTo(Map.of("arg1", "argVal"));
        assertThat(environment.getExecutionStepInfo().simplePrint()).isEqualTo("String");
        assertThat(environment.getExecutionStepInfo().getPath().toList()).containsExactly("child", "test");
        assertThat(environment.getExecutionStepInfo().getParent().getUnwrappedNonNullType()).isSameAs(environment.getParentType());
        assertThat(environment.getExecutionId()).isEqualTo(executionId);
    }

    @Test
    public void executionStepInfoRetainsArgumentAndParentMetadataThroughObjectLists() {
        List<ExecutionStepInfo> steps = new ArrayList<>();
        DataFetcher<Object> friendsFetcher = environment -> {
            steps.add(environment.getExecutionStepInfo());
            return environment.<Map<String, Object>>getSource().get("friends");
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("hero", environment -> {
                    steps.add(environment.getExecutionStepInfo());
                    return environment.getRoot();
                }))
                .type("User", type -> type.dataFetcher("friends", friendsFetcher).dataFetcher("mates", friendsFetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("execution-step-info-retains-argument-and-parent-metadata-through-object-lists-schema"), wiring);
        Map<String, Object> bilbo = Map.of("name", "bilbo", "friends", List.of());
        Map<String, Object> gandalf = Map.of("name", "gandalf", "friends", List.of(bilbo));
        Map<String, Object> frodo = Map.of("name", "frodo", "friends", List.of(bilbo, gandalf));
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("execution-step-info-retains-argument-and-parent-metadata-through-object-lists-query"))
                .root(Map.of("name", "samwise", "friends", List.of(bilbo, gandalf, frodo))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(steps).hasSize(5);
        ExecutionStepInfo hero = steps.get(0);
        assertStep(hero, "/hero", "User", "hero");
        assertThat(hero.getParent().getPath().isRootPath()).isTrue();
        assertThat(hero.getParent().simplePrint()).isEqualTo("Query");
        assertThat(hero.getArguments()).isEqualTo(Map.of("id", "1234"));
        ExecutionStepInfo friends = steps.get(1);
        assertStep(friends, "/hero/friends", "[User]", "friends");
        assertStep(friends.getParent(), "/hero", "User", "hero");
        assertThat(friends.getParent().getArguments()).isEqualTo(Map.of("id", "1234"));
        assertThat(friends.getArguments()).isEqualTo(Map.of("closeFriends", true));
        for (int index = 0; index < 3; index++) {
            String parentPath = "/hero/friends[" + index + "]";
            ExecutionStepInfo mates = steps.get(index + 2);
            assertStep(mates, parentPath + "/mates", "[User]", "mates");
            assertStep(mates.getParent(), parentPath, "User", "friends");
        }
    }

    @Test
    public void executionStepInfoKeepsAllListIndicesAndResolvedAbstractTypes() {
        List<ExecutionStepInfo> namesSteps = new ArrayList<>();
        DataFetcher<Object> namesFetcher = environment -> {
            namesSteps.add(environment.getExecutionStepInfo());
            return null;
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Pet", type -> type.typeResolver(environment ->
                        environment.getSchema().getObjectType(environment.<Map<String, String>>getObject().get("__typename"))))
                .type("Dog", type -> type.dataFetcher("names", namesFetcher))
                .type("Cat", type -> type.dataFetcher("names", namesFetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("execution-step-info-keeps-all-list-indices-and-resolved-abstract-types-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-step-info-keeps-all-list-indices-and-resolved-abstract-types-query"))
                .root(Map.of("pets", List.of(List.of(Map.of("__typename", "Dog")), List.of(Map.of("__typename", "Cat"))))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("pets", List.of(List.of(singletonMap("names", null)), List.of(singletonMap("names", null)))));
        assertThat(namesSteps).satisfiesExactly(
                dog -> assertNestedPetStep(dog, 0, "Dog"),
                cat -> assertNestedPetStep(cat, 1, "Cat"));
    }

    @Test
    public void mergedObjectSelectionsKeepBothChildSelectionsAndFetchOnce() {
        List<Field> fieldOccurrences = new ArrayList<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("me", environment -> {
            fieldOccurrences.addAll(environment.getMergedField().getFields());
            return Map.of("firstname", "Ada", "lastname", "Lovelace");
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("merged-object-selections-keep-both-child-selections-and-fetch-once-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merged-object-selections-keep-both-child-selections-and-fetch-once-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("me", Map.of("firstname", "Ada", "lastname", "Lovelace")));
        assertThat(fieldOccurrences).hasSize(2).allSatisfy(field -> assertThat(field.getName()).isEqualTo("me"));
        assertThat(fieldOccurrences).extracting(ExecutionContractTest::onlyChildName).containsExactly("firstname", "lastname");
    }

    @Test
    public void mergedFieldPreservesSeparateDirectivesForEachOccurrence() {
        List<Field> fieldOccurrences = new ArrayList<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("echo", environment -> {
            fieldOccurrences.addAll(environment.getMergedField().getFields());
            return "value";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("merged-field-preserves-separate-directives-for-each-occurrence-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merged-field-preserves-separate-directives-for-each-occurrence-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "value"));
        assertThat(fieldOccurrences).hasSize(2).allSatisfy(field -> assertThat(field.getName()).isEqualTo("echo"));
        assertThat(fieldOccurrences).extracting(field -> field.getDirectives().stream().map(Directive::getName).toList())
                .containsExactly(List.of("one"), List.of("two"));
    }

    @Test
    public void nestedFieldsAreCollectedInSelectionOrder() {
        List<Field> selections = new ArrayList<>();
        DataFetcher<?> fetcher = environment -> {
            selections.addAll(environment.getMergedField().getFields());
            return environment.getField().getName();
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Child", type -> type
                .dataFetcher("bar1", fetcher).dataFetcher("bar2", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("nested-fields-are-collected-in-selection-order-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("nested-fields-are-collected-in-selection-order-query"))
                .root(Map.of("foo", Map.of())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", Map.of("bar1", "bar1", "bar2", "bar2")));
        assertThat(selections).extracting(Field::getName).containsExactly("bar1", "bar2");
    }

    @Test
    public void inlineFragmentOnAnInterfaceContributesItsFieldToAConcreteType() {
        List<Field> selections = new ArrayList<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Test", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("TestImpl")))
                .type("TestImpl", type -> type.dataFetcher("fieldOnInterface", environment -> {
                    selections.addAll(environment.getMergedField().getFields());
                    return "value";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("inline-fragment-on-an-interface-contributes-its-field-to-a-concrete-type-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("inline-fragment-on-an-interface-contributes-its-field-to-a-concrete-type-query"))
                .root(Map.of("bar1", Map.of())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("bar1", Map.of("fieldOnInterface", "value")));
        assertThat(selections).extracting(Field::getName).containsExactly("fieldOnInterface");
    }

    @Test
    public void inlineFragmentAndDirectSelectionFetchTheMergedResponseKeyOnce() {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("echo", environment -> {
            fetches.incrementAndGet();
            return "value";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("inline-fragment-and-direct-selection-fetch-the-merged-response-key-once-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("inline-fragment-and-direct-selection-fetch-the-merged-response-key-once-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "value"));
        assertThat(fetches).hasValue(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"materialized", "all futures", "mixed"})
    public void nestedExecutionAcceptsMaterializedAndPromisedObjectValues(String mode) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("foo", environment -> maybePromise(
                        mode, true, environment.<Map<String, Object>>getSource().get("foo"))))
                .type("Foo", type -> type.dataFetcher("bar", environment -> maybePromise(
                        mode, false, environment.<Map<String, Object>>getSource().get("bar")))
                        .dataFetcher("name", environment -> maybePromise(
                                mode, false, environment.<Map<String, Object>>getSource().get("name"))))
                .type("Bar", type -> type.dataFetcher("foo", environment -> maybePromise(
                        mode, true, environment.<Map<String, Object>>getSource().get("foo"))))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("nested-execution-accepts-materialized-and-promised-object-values-schema"), wiring);
        Map<String, Object> expected = Map.of("foo", Map.of("bar", Map.of("foo", Map.of("name", "stop"))));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("nested-execution-accepts-materialized-and-promised-object-values-query")).root(expected).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, expected);
    }

    // Query and mutation scheduling

    @ParameterizedTest(name = "[{index}] incremental={0}")
    @ValueSource(booleans = {true, false})
    public void queryStartsSiblingFetchesBeforeEitherValueIsReady(boolean incremental) {
        CompletableFuture<String> first = new CompletableFuture<>();
        CompletableFuture<String> second = new CompletableFuture<>();
        List<String> invocations = new CopyOnWriteArrayList<>();
        GraphQL graphQL = schedulingGraphQL(first, second, invocations);
        ExecutionInput input = schedulingRequest(DOCUMENTS.text("query-starts-sibling-fetches-before-either-value-is-ready-query"), incremental);

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(invocations).isEqualTo(List.of("first", "second"));
        assertThat(pending).isNotDone();
        second.complete("B");
        assertThat(pending).isNotDone();
        first.complete("A");
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSchedulingResult(result);
    }

    @ParameterizedTest(name = "[{index}] incremental={0}")
    @ValueSource(booleans = {true, false})
    public void mutationsWaitForThePreviousFieldToComplete(boolean incremental) {
        CompletableFuture<String> first = new CompletableFuture<>();
        CompletableFuture<String> second = new CompletableFuture<>();
        List<String> invocations = new CopyOnWriteArrayList<>();
        GraphQL graphQL = schedulingGraphQL(first, second, invocations);
        ExecutionInput input = schedulingRequest(DOCUMENTS.text("mutations-wait-for-the-previous-field-to-complete-query"), incremental);

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(invocations).isEqualTo(List.of("first"));
        assertThat(pending).isNotDone();
        first.complete("A");
        assertThat(invocations).isEqualTo(List.of("first", "second"));
        assertThat(pending).isNotDone();
        second.complete("B");
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSchedulingResult(result);
    }

    @ParameterizedTest(name = "[{index}] incremental={0}")
    @ValueSource(booleans = {true, false})
    public void alreadyCompletedFuturesProduceTheSameValue(boolean incremental) {
        List<String> invocations = new CopyOnWriteArrayList<>();
        GraphQL graphQL = schedulingGraphQL(CompletableFuture.completedFuture("A"), CompletableFuture.completedFuture("B"),
                invocations);
        ExecutionInput input = schedulingRequest(DOCUMENTS.text("query-starts-sibling-fetches-before-either-value-is-ready-query"), incremental);

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isDone();
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();
        assertSchedulingResult(result);
        assertThat(invocations).isEqualTo(List.of("first", "second"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("immediateFetchers")
    public void immediateFetchersProduceResultsInFieldOrder(String scenario, boolean blocking, boolean incremental) {
        AtomicInteger position = new AtomicInteger();
        DataFetcher<?> fetcher = environment -> {
            String value = "world" + position.incrementAndGet();
            return blocking ? value : CompletableFuture.completedFuture(value);
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("first", fetcher).dataFetcher("second", fetcher).dataFetcher("third", fetcher)).build();
        GraphQL.Builder configuration = ContractSchema.graphQLBuilder(
                DOCUMENTS.text("immediate-fetchers-produce-results-in-field-order-schema"), wiring);
        if (!blocking) {
            configuration.queryExecutionStrategy(new AsyncSerialExecutionStrategy());
        }
        GraphQL graphQL = configuration.build();
        ExecutionInput input = schedulingRequest(blocking ? DOCUMENTS.text("query-starts-sibling-fetches-before-either-value-is-ready-query") : DOCUMENTS.text("immediate-fetchers-produce-results-in-field-order-query"), incremental);

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isDone();
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();
        assertSuccessfulData(result, blocking ? Map.of("first", "world1", "second", "world2")
                : Map.of("first", "world1", "second", "world2", "third", "world3"));
    }

    @ParameterizedTest(name = "incremental={0}")
    @ValueSource(booleans = {false, true})
    public void failingInstrumentationDuringFieldCombinationFailsTheExecutionFuture(boolean incremental) {
        IllegalStateException failure = new IllegalStateException("Exception raised from instrumentation");
        FieldValuesInstrumentation instrumentation = new FieldValuesInstrumentation(() -> {
            throw failure;
        });
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("first", environment -> CompletableFuture.completedFuture("world"))
                .dataFetcher("second", environment -> CompletableFuture.completedFuture("world2"))).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("failing-instrumentation-during-field-combination-fails-the-execution-future-schema"), wiring)
                .instrumentation(instrumentation).build();
        ExecutionInput input = schedulingRequest(DOCUMENTS.text("query-starts-sibling-fetches-before-either-value-is-ready-query"), incremental);

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isCompletedExceptionally();
        Throwable throwable = pending.handle((result, error) -> error).orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(throwable).hasRootCause(failure);
    }

    // Request context and cancellation

    @Test
    public void localContextFlowsDownEachAliasIndependentlyOfRequestContext() {
        String sdl = DOCUMENTS.text("local-context-flows-down-each-alias-independently-of-request-context-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("outer", environment -> {
                    String channel = environment.getArgument("channel");
                    return DataFetcherResult.newResult()
                            .localContext(channel)
                            .data(Map.of("inner", Map.of()))
                            .build();
                }))
                .type("Inner", inner -> inner.dataFetcher("trace", environment -> {
                    String requestId = environment.getGraphQlContext().get("requestId");
                    String channel = environment.getLocalContext();
                    return requestId + "/" + channel;
                }))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("local-context-flows-down-each-alias-independently-of-request-context-query")).graphQLContext(Map.of("requestId", "R")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(
                "first", Map.of("inner", Map.of("trace", "R/one")),
                "second", Map.of("inner", Map.of("trace", "R/two"))));
    }

    @Test
    public void inputCancelledBeforeExecutionNeverCallsAFetcher() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("input-cancelled-before-execution-never-calls-a-fetcher-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("value", environment -> fetches.incrementAndGet())).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).build();
        input.cancel();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertCancelled(result);
    }

    @ParameterizedTest(name = "[{index}] retain partial data={0}")
    @ValueSource(booleans = {true, false})
    public void partialResultsOnCancellationDependOnRequestSettings(boolean retainPartialData) {
        CompletableFuture<String> slow = new CompletableFuture<>();
        AtomicInteger starts = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("fast", environment -> "fast-value")
                        .dataFetcher("slow", environment -> {
                            starts.incrementAndGet();
                            return slow;
                        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("partial-results-on-cancellation-depend-on-request-settings-schema"), wiring);
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("partial-results-on-cancellation-depend-on-request-settings-query"));
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(retainPartialData);
        ExecutionInput input = builder.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        assertThat(starts.get()).isEqualTo(1);
        assertThat(pending).isNotDone();
        input.cancel();
        slow.complete("late");
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertCancelled(result);
        if (retainPartialData) {
            Map<String, Object> data = result.getData();
            assertThat(data.get("fast")).isEqualTo("fast-value");
            assertThat(data.get("slow")).isNull();
            return;
        }
        assertThat(result.<Object>getData()).isNull();
    }

    @Test
    public void cancellingAfterOperationCompletesDoesNotChangeItsResult() {
        CompletableFuture<String> first = new CompletableFuture<>();
        CompletableFuture<String> second = new CompletableFuture<>();
        List<String> invocations = new CopyOnWriteArrayList<>();
        GraphQL graphQL = schedulingGraphQL(first, second, invocations);
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("query-starts-sibling-fetches-before-either-value-is-ready-query"));
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(true);
        ExecutionInput input = builder.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        first.complete("A");
        second.complete("B");
        ExecutionResult original = pending.orTimeout(5, TimeUnit.SECONDS).join();
        input.cancel();
        ExecutionResult afterCancellation = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSchedulingResult(original);
        assertThat(afterCancellation).isSameAs(original);
    }

    @Test
    public void earlierFetcherFailureSurvivesLaterCancellation() {
        RuntimeException failure = new IllegalStateException("boom");
        CompletableFuture<String> pendingValue = new CompletableFuture<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("failing", environment -> CompletableFuture.failedFuture(failure))
                .dataFetcher("pending", environment -> pendingValue)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("earlier-fetcher-failure-survives-later-cancellation-schema"), wiring);
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("earlier-fetcher-failure-survives-later-cancellation-query"));
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(true);
        ExecutionInput input = builder.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isNotDone();
        input.cancel();
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();
        pendingValue.complete("late");

        assertThat(result.getErrors()).anySatisfy(error -> assertThat(error)
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, fetched -> {
                    assertThat(fetched.getException()).isSameAs(failure);
                    assertThat(fetched.getPath()).containsExactly("failing");
                }));
        assertThat(result.getErrors()).anySatisfy(error -> assertThat(error.getErrorType()).isEqualTo(ErrorType.ExecutionAborted));
    }

    @Test
    public void cancellationKeepsAlreadyCombinedSingleFieldValue() {
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-query")).root(Map.of("value", "kept"));
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(true);
        ExecutionInput input = builder.build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("instrumentation-can-replace-the-query-execution-strategy-schema"), RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(new FieldValuesInstrumentation(input::cancel)).build();

        ExecutionResult result = graphQL.execute(input);

        assertCancelled(result);
        assertThat(result.<Object>getData()).isEqualTo(Map.of("value", "kept"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"single nested field", "multiple nested fields"})
    public void cancellationPreservesCompletedValuesInsidePendingObjects(String scenario) {
        CompletableFuture<String> slow = new CompletableFuture<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Value", type -> type.dataFetcher("slow", environment -> slow))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("cancellation-preserves-completed-values-inside-pending-objects-schema"), wiring);
        String operation = DOCUMENTS.text("cancellation-preserves-completed-values-inside-pending-objects-query");
        boolean several = "multiple nested fields".equals(scenario);
        if (several) {
            operation = DOCUMENTS.text("cancellation-preserves-completed-values-inside-pending-objects-query-2");
        }
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(operation)
                .root(Map.of("first", Map.of("fast", "A"), "second", Map.of("fast", "B")));
        GraphQL.unusualConfiguration(builder).cancellation().capturePartialResultsOnCancel(true);
        ExecutionInput input = builder.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isNotDone();
        input.cancel();
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();
        slow.complete("late");

        assertThat(result.getErrors()).isNotEmpty().allSatisfy(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ExecutionAborted);
            assertThat(error.getMessage()).contains("asked to be cancelled");
        });
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("first", partialObject("A"));
        if (several) {
            expected.put("second", partialObject("B"));
        }
        assertThat(result.<Object>getData()).isEqualTo(expected);
    }

    // DataLoader dispatch

    @ParameterizedTest(name = "[{index}] dispatch={0}")
    @ValueSource(strings = {"default", "chaining", "exhausted"})
    public void siblingFieldsBatchAndShareCachedKeys(String mode) {
        List<List<Integer>> batches = new ArrayList<>();
        DataLoader<Integer, String> names = DataLoaderFactory.newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys.stream().map(id -> "user-" + id).toList());
        });
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("users", environment -> List.of(
                        Map.of("id", 1), Map.of("id", 2), Map.of("id", 1))))
                .type("User", user -> user.dataFetcher("name", environment -> {
                    Map<String, Integer> source = environment.getSource();
                    return environment.<Integer, String>getDataLoader("names").load(source.get("id"));
                }))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("sibling-fields-batch-and-share-cached-keys-schema"),
                wiring);
        ExecutionInput input = dataLoaderRequest(DOCUMENTS.text("sibling-fields-batch-and-share-cached-keys-query"),
                new DataLoaderRegistry().register("names", names), mode);

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("users", List.of(Map.of("id", 1, "name", "user-1"),
                Map.of("id", 2, "name", "user-2"), Map.of("id", 1, "name", "user-1"))));
        assertThat(batches).isEqualTo(List.of(List.of(1, 2)));
    }

    @ParameterizedTest(name = "[{index}] dispatch={0}")
    @ValueSource(strings = {"chaining", "exhausted"})
    public void chainedLoadsDispatchThroughARequest(String mode) {
        List<List<Integer>> idsLoaded = new ArrayList<>();
        List<List<String>> namesLoaded = new ArrayList<>();
        DataLoader<Integer, String> identify = DataLoaderFactory.newDataLoader(keys -> {
            idsLoaded.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys.stream().map(id -> "id-" + id).toList());
        });
        DataLoader<String, String> lookup = DataLoaderFactory.newDataLoader(keys -> {
            namesLoaded.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys.stream().map(id -> "name-for-" + id).toList());
        });
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("name", environment -> {
                    Integer id = environment.getArgument("id");
                    DataLoader<String, String> loader = environment.getDataLoader("lookup");
                    return environment.<Integer, String>getDataLoader("identify").load(id).thenCompose(loader::load);
                }))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("chained-loads-dispatch-through-a-request-schema"), wiring);
        DataLoaderRegistry registry = new DataLoaderRegistry().register("identify", identify).register("lookup", lookup);
        ExecutionInput input = dataLoaderRequest(DOCUMENTS.text("chained-loads-dispatch-through-a-request-query"), registry, mode);

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("a", "name-for-id-1", "b", "name-for-id-2"));
        assertThat(idsLoaded).isEqualTo(List.of(List.of(1, 2)));
        assertThat(namesLoaded.stream().flatMap(List::stream).toList()).isEqualTo(List.of("id-1", "id-2"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedBatchModes")
    public void nestedListFieldsBatchEachLoaderOnce(String configuration, String mode, boolean incremental,
                                                    boolean parallelRoots, boolean asynchronousBatch) {
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            NestedBatchFixture fixture = new NestedBatchFixture(parallelRoots, asynchronousBatch, executor);
            GraphQL graphQL = ContractSchema.graphQL(SHOP_SCHEMA, fixture.wiring());
            ExecutionInput input = dataLoaderRequest(shopOperation(parallelRoots), fixture.registry(), mode);
            GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(incremental);

            ExecutionResult result = graphQL.executeAsync(input).orTimeout(10, TimeUnit.SECONDS).join();

            assertSuccessfulData(result, fixture.expected());
            List<String> shopKeys = new ArrayList<>(List.of("shop-1", "shop-2", "shop-3"));
            if (parallelRoots) {
                shopKeys.addAll(List.of("exshop-1", "exshop-2", "exshop-3"));
            }
            assertThat(fixture.getShopBatches()).singleElement()
                    .satisfies(keys -> assertThat(keys).containsExactlyInAnyOrderElementsOf(shopKeys));
            assertThat(fixture.getDepartmentBatches()).singleElement().satisfies(keys ->
                    assertThat(keys).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9));
        } finally {
            executor.shutdownNow();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("companyOperationModes")
    public void dataLoaderCompletesCompanyOperationsWithDifferentStrategies(String configuration, boolean mutation,
                                                                             boolean querySerial, boolean mutationSerial) {
        DataLoader<String, List<Map<String, String>>> projects = DataLoaderFactory.newDataLoader(keys ->
                CompletableFuture.completedFuture(keys.stream().map(ExecutionContractTest::companyProjects).toList()));
        List<Map<String, String>> companies = IntStream.rangeClosed(1, 3)
                .mapToObj(number -> Map.of("name", "Company " + number)).toList();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("companies", environment -> companies))
                .type("Mutation", type -> type.dataFetcher("addCompany", environment -> Map.of("name", "Company 4")))
                .type("Company", type -> type.dataFetcher("projects", environment ->
                        environment.getDataLoader("projects").load(environment.<Map<String, String>>getSource().get("name"))))
                .build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(COMPANY_SCHEMA, wiring)
                .queryExecutionStrategy(executionStrategy(querySerial)).mutationExecutionStrategy(executionStrategy(mutationSerial))
                .build();
        String operation = mutation ? DOCUMENTS.text("data-loader-completes-company-operations-with-different-strategies-query")
                : DOCUMENTS.text("data-loader-completes-company-operations-with-different-strategies-query-2");
        ExecutionInput input = dataLoaderRequest(operation, new DataLoaderRegistry().register("projects", projects), "default");

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        Map<String, Object> expected = mutation ? Map.of("addCompany", companyWithProjects("Company 4"))
                : Map.of("companies", companies.stream().map(company -> companyWithProjects(company.get("name"))).toList());
        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "default"})
    public void dataLoaderMismatchCompletesWithAListTypeError(String mode) {
        DataLoader<Object, Object> todos = DataLoaderFactory.newDataLoader(keys ->
                CompletableFuture.completedFuture(List.of(Map.of("a", "map instead of a list of todos"))));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query ->
                query.dataFetcher("getTodos", environment -> environment.getDataLoader("todos").load(environment))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("data-loader-mismatch-completes-with-a-list-type-error-schema"), wiring);
        ExecutionInput input = dataLoaderRequest(DOCUMENTS.text("data-loader-mismatch-completes-with-a-list-type-error-query"), new DataLoaderRegistry().register("todos", todos), mode);

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("getTodos", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(TypeMismatchError.class, error -> {
            assertThat(error.getPath()).containsExactly("getTodos");
            assertThat(error.getMessage()).isEqualTo("Can't resolve value (/getTodos) : type mismatch error, expected type LIST");
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "default"})
    public void dataLoaderBatchesExactlyOncePerTreeLevel(String mode) {
        List<List<Integer>> batches = new ArrayList<>();
        DataLoader<Integer, List<Map<String, Integer>>> children = DataLoaderFactory.newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys.stream()
                    .map(id -> id >= 4 ? List.<Map<String, Integer>>of() : List.of(Map.of("id", 2 * id), Map.of("id", 2 * id + 1)))
                    .toList());
        });
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Node", type -> type.dataFetcher("childNodes", environment ->
                        environment.getDataLoader("children").load(environment.<Map<String, Integer>>getSource().get("id"))))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(
                DOCUMENTS.text("data-loader-batches-exactly-once-per-tree-level-schema"), wiring);
        String operation = DOCUMENTS.text("data-loader-batches-exactly-once-per-tree-level-query");
        ExecutionInput input = dataLoaderRequest(operation, new DataLoaderRegistry().register("children", children), mode)
                .transform(builder -> builder.root(Map.of("root", Map.of("id", 1))));

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("root", treeNode(1, treeNode(2, treeNode(4), treeNode(5)),
                treeNode(3, treeNode(6), treeNode(7)))));
        assertThat(batches).containsExactly(List.of(1), List.of(2, 3), List.of(4, 5, 6, 7));
    }

    // Relay pagination

    @Test
    public void appliesTheCursorAndReportsPageBoundaries() {
        GraphQL graphQL = connectionGraphQL(List.of("a", "b", "c"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("applies-the-cursor-and-reports-page-boundaries-query")).variables(Map.of("after", cursor("0"))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("items", Map.of(
                "edges", List.of(Map.of("node", "b", "cursor", cursor("1"))),
                "pageInfo", Map.of("hasPreviousPage", true, "hasNextPage", true))));
    }

    @ParameterizedTest(name = "[{index}] offset={0}")
    @ValueSource(ints = {1, 3, Integer.MAX_VALUE})
    public void cursorAtOrAfterTheLastOffsetReturnsAnEmptyConnection(int offset) {
        GraphQL graphQL = connectionGraphQL(List.of("a", "b"));
        ExecutionInput input = ExecutionInput.newExecutionInput(
                        DOCUMENTS.text("cursor-at-or-after-the-last-offset-returns-an-empty-connection-query"))
                .variables(Map.of("after", cursor(Integer.toString(offset))))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("items", Map.of("edges", List.of())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("connectionNodes")
    public void connectionPreservesEmptyAndNullableNodes(List<String> nodes, List<Map<String, String>> edges) {
        GraphQL graphQL = connectionGraphQL(nodes);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("connection-preserves-empty-and-nullable-nodes-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("items", Map.of("edges", edges)));
    }

    @ParameterizedTest(name = "[{index}] argument={0}, cursor={1}")
    @MethodSource("invalidCursors")
    public void rejectsInvalidCursorsAtTheConnectionField(String argument, String invalidCursor) {
        GraphQL graphQL = connectionGraphQL(List.of("a", "b"));
        String query = DOCUMENTS.text("rejects-invalid-cursors-at-the-connection-field-query")
                .formatted(argument);
        ExecutionInput input = ExecutionInput.newExecutionInput(query)
                .variables(Map.of("cursor", invalidCursor))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("alias", null));
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getPath()).isEqualTo(List.of("alias"));
                    assertThat(error.getException()).isInstanceOf(InvalidCursorException.class);
                });
    }

    // Parameter sources

    private static Stream<Arguments> nestedBatchModes() {
        List<Arguments> variants = new ArrayList<>();
        for (boolean asynchronousBatch : List.of(false, true)) {
            for (boolean parallelRoots : List.of(false, true)) {
                addNestedBatchModes(variants, parallelRoots, asynchronousBatch);
            }
        }
        return variants.stream();
    }

    private static void addNestedBatchModes(List<Arguments> variants, boolean parallelRoots, boolean asynchronousBatch) {
        for (String mode : List.of("chaining", "exhausted", "default")) {
            for (boolean incremental : List.of(false, true)) {
                String label = mode + ", incremental=" + incremental + ", multiple roots=" + parallelRoots
                        + ", async batch=" + asynchronousBatch;
                variants.add(arguments(label, mode, incremental, parallelRoots, asynchronousBatch));
            }
        }
    }

    private static Stream<Arguments> companyOperationModes() {
        return Stream.of(
                arguments("mutation - spec compliant", true, false, true),
                arguments("mutation - all serial", true, true, true),
                arguments("mutation - non spec compliant", true, false, false),
                arguments("query - spec compliant", false, false, true),
                arguments("query - all serial", false, true, true),
                arguments("query - non spec compliant", false, false, false));
    }

    private static Stream<Arguments> equivalentStrategies() {
        return Stream.of(
                arguments("parallel", new AsyncExecutionStrategy()),
                arguments("serial", new AsyncSerialExecutionStrategy()),
                arguments("breadth-first blocking fetch", new BatchingQueryStrategy(false)),
                arguments("breadth-first concurrent fetch", new BatchingQueryStrategy(true)));
    }

    private static Stream<Arguments> immediateFetchers() {
        return Stream.of(
                arguments("blocking incremental=false", true, false),
                arguments("blocking incremental=true", true, true),
                arguments("completed futures", false, false));
    }

    private static Stream<Arguments> directiveArgumentExamples() {
        return Stream.of(
                arguments("explicit timeout", DOCUMENTS.text("directive-argument-examples-directive"), 100),
                arguments("default timeout", DOCUMENTS.text("directive-argument-examples-directive-2"), -1));
    }

    private static Stream<Arguments> builtInConditions() {
        return Stream.of(
                arguments("skip true", DOCUMENTS.text("built-in-conditions-directive"), false),
                arguments("skip false", DOCUMENTS.text("built-in-conditions-directive-2"), true),
                arguments("include false", DOCUMENTS.text("built-in-conditions-directive-3"), false),
                arguments("include true", DOCUMENTS.text("built-in-conditions-directive-4"), true),
                arguments("no directives", "", true));
    }

    private static Stream<Arguments> customConditions() {
        return Stream.of(
                arguments("disabled literal flag", DOCUMENTS.text("custom-conditions-query"),
                        Map.of(), Map.of("always", "a")),
                arguments("enabled literal flag", DOCUMENTS.text("custom-conditions-query-2"),
                        Map.of(), Map.of("always", "a", "selection", "b")),
                arguments("enabled variable flag",
                        DOCUMENTS.text("custom-conditions-query-3"),
                        Map.of("flag", "ON"), Map.of("always", "a", "selection", "b")),
                arguments("disabled nested field", DOCUMENTS.text("custom-conditions-query-4"),
                        Map.of(), Map.of("always", "a", "pet", Map.of("name", "Fido"))));
    }

    private static Stream<Arguments> connectionNodes() {
        return Stream.of(
                arguments(named("empty connection", List.of()), List.of()),
                arguments(named("connection with a null node", Arrays.asList("a", null, "b")),
                        List.of(Map.of("node", "a"), singletonMap("node", null), Map.of("node", "b"))));
    }

    private static Stream<Arguments> invalidCursors() {
        return Stream.of(
                arguments("after", "04/29/2017"),
                arguments("after", "not-base64"),
                arguments("after", cursor("not-an-offset")),
                arguments("after", cursor("-5")),
                arguments("before", cursor("-5")),
                arguments("after", Base64.getEncoder().encodeToString("another-prefix:1".getBytes(StandardCharsets.UTF_8))));
    }

    // Fixtures and assertions

    private static String onlyChildName(Field field) {
        return ((Field) field.getSelectionSet().getSelections().get(0)).getName();
    }

    private static Object maybePromise(String mode, boolean parentField, Object value) {
        return "all futures".equals(mode) || ("mixed".equals(mode) && parentField)
                ? CompletableFuture.supplyAsync(() -> value) : value;
    }

    private static Map<String, Object> partialObject(String value) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("fast", value);
        data.put("slow", null);
        return data;
    }

    private static void assertTimeout(List<QueryAppliedDirective> applied, int value) {
        assertThat(applied).singleElement().satisfies(directive -> {
            assertThat(directive.getName()).isEqualTo("timeout");
            assertThat(directive.getArguments()).singleElement().satisfies(argument -> {
                assertThat(argument.getName()).isEqualTo("ms");
                assertThat(((GraphQLNamedType) argument.getType()).getName()).isEqualTo("Int");
                assertThat(argument.<Integer>getValue()).isEqualTo(value);
            });
        });
    }

    private static void assertStep(ExecutionStepInfo step, String path, String type, String field) {
        assertThat(step.getPath().toString()).isEqualTo(path);
        assertThat(step.simplePrint()).isEqualTo(type);
        assertThat(step.getField().getName()).isEqualTo(field);
    }

    private static void assertNestedPetStep(ExecutionStepInfo names, int index, String type) {
        String outer = "/pets[" + index + "]";
        assertStep(names, outer + "[0]/names", "[String]", "names");
        assertStep(names.getParent(), outer + "[0]", type, "pets");
        assertStep(names.getParent().getParent(), outer, "[Pet]", "pets");
        assertStep(names.getParent().getParent().getParent(), "/pets", "[[Pet]]", "pets");
    }

    private static boolean isFlagEnabled(ConditionalNodeDecisionEnvironment environment) {
        return environment.getDirectives().stream()
                .filter(directive -> directive.getName().equals("featureFlag"))
                .allMatch(directive -> "ON".equals(ValuesResolver.getArgumentValues(
                        environment.getGraphQlSchema().getDirective("featureFlag").getArguments(),
                        directive.getArguments(), environment.getVariables(), environment.getGraphQLContext(),
                        Locale.ENGLISH).get("flagName")));
    }

    private static ExecutionInput schedulingRequest(String query, boolean incremental) {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(query);
        GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(incremental);
        return input.build();
    }

    private static GraphQL schedulingGraphQL(CompletableFuture<String> first, CompletableFuture<String> second,
                                   List<String> invocations) {
        String sdl = DOCUMENTS.text("scheduling-graph-ql-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("first", env -> startFetch("first", invocations, first))
                        .dataFetcher("second", env -> startFetch("second", invocations, second)))
                .type("Mutation", mutation -> mutation.dataFetcher("first", env -> startFetch("first", invocations, first))
                        .dataFetcher("second", env -> startFetch("second", invocations, second)))
                .build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static CompletableFuture<String> startFetch(String name, List<String> invocations, CompletableFuture<String> value) {
        invocations.add(name);
        return value;
    }

    private static void assertSchedulingResult(ExecutionResult result) {
        assertSuccessfulData(result, Map.of("first", "A", "second", "B"));
    }

    private static void assertCancelled(ExecutionResult result) {
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ExecutionAborted);
            assertThat(error.getMessage()).contains("asked to be cancelled");
        });
    }

    private static ExecutionInput dataLoaderRequest(String query, DataLoaderRegistry registry, String mode) {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(query).dataLoaderRegistry(registry);
        GraphQL.unusualConfiguration(input).dataloaderConfig()
                .enableDataLoaderChaining("chaining".equals(mode))
                .enableDataLoaderExhaustedDispatching("exhausted".equals(mode));
        return input.build();
    }

    private static String shopOperation(boolean multipleRoots) {
        if (!multipleRoots) {
            return DOCUMENTS.text("shop-operation-query");
        }
        return DOCUMENTS.text("shop-operation-query-2");
    }

    private static ExecutionStrategy executionStrategy(boolean serial) {
        return serial ? new AsyncSerialExecutionStrategy() : new AsyncExecutionStrategy();
    }

    private static List<Map<String, String>> companyProjects(String company) {
        return IntStream.rangeClosed(1, 5).mapToObj(index -> Map.of("name", company + " project " + index)).toList();
    }

    private static Map<String, Object> companyWithProjects(String name) {
        return Map.of("name", name, "projects", companyProjects(name));
    }

    @SafeVarargs
    private static Map<String, Object> treeNode(int id, Map<String, Object>... children) {
        return Map.of("id", id, "childNodes", List.of(children));
    }

    private static GraphQL connectionGraphQL(List<String> values) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("items", new SimpleListConnection<>(values, "fixture:")))
                .build();
        return ContractSchema.graphQL(CONNECTION_SCHEMA, wiring);
    }

    private static String cursor(String offset) {
        return Base64.getEncoder().encodeToString(("fixture:" + offset).getBytes(StandardCharsets.UTF_8));
    }
}

package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.contract.helper.AsyncResponseStateInstrumentation;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.LegacyFieldFetchInstrumentation;
import graphql.contract.helper.OperationTraceInstrumentation;
import graphql.contract.helper.ReplaceOperationInput;
import graphql.contract.helper.ResponseStateInstrumentation;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.ExecutionStrategy;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.NoContextChainedInstrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.AstPrinter;
import graphql.parser.Parser;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.DataFetcher;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.StaticDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class InstrumentationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/instrumentation-documents.yaml");
    private static final String TRACING_SCHEMA = DOCUMENTS.text("tracing-schema");
    private static final String HERO = DOCUMENTS.text("hero");
    private static final Map<String, Object> HERO_SOURCE = Map.of("id", "2001", "name", "R2-D2",
            "appearsIn", List.of("EMPIRE"));
    private static final String QUERY_SCHEMA = DOCUMENTS.text("query-schema");
    private static final Map<String, Object> HERO_DATA = Map.of("hero", Map.of("id", "2001", "appearsIn", List.of("EMPIRE")));

    @ParameterizedTest(name = "{0}")
    @MethodSource("executionModes")
    public void defaultTracingRecordsAllResolversAndRequestPhases(String mode) {
        GraphQL graphQL = tracedGraphQL(mode, new TracingInstrumentation());
        ExecutionInput input = ExecutionInput.newExecutionInput(HERO).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, HERO_DATA);
        Map<String, Object> tracing = trace(result);
        long duration = positiveNumber(tracing, "duration");
        Map<String, Object> parsing = section(tracing, "parsing");
        Map<String, Object> validation = section(tracing, "validation");
        positiveNumber(parsing, "startOffset");
        positiveNumber(validation, "startOffset");
        List<Map<String, Object>> resolvers = resolvers(tracing);
        assertThat(resolvers).hasSize(3);
        assertResolver(resolvers.get(0), "hero", List.of("hero"), "QueryType", "Character");
        assertResolver(resolvers.get(1), "id", List.of("hero", "id"), "Droid", "String!");
        assertResolver(resolvers.get(2), "appearsIn", List.of("hero", "appearsIn"), "Droid", "[Episode]");
        long fieldTime = resolvers.stream().mapToLong(resolver -> positiveNumber(resolver, "duration")).sum();
        assertThat(duration).isGreaterThanOrEqualTo(
                positiveNumber(parsing, "duration") + positiveNumber(validation, "duration") + fieldTime);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("executionModes")
    public void tracingCanOmitPropertyDataFetchers(String mode) {
        GraphQL graphQL = tracedGraphQL(mode, new TracingInstrumentation(
                TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(false)));
        ExecutionInput input = ExecutionInput.newExecutionInput(HERO).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, HERO_DATA);
        assertThat(resolvers(trace(result))).singleElement().satisfies(resolver ->
                assertResolver(resolver, "hero", List.of("hero"), "QueryType", "Character"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("executionModes")
    public void tracingCanOmitIntrospectionResolvers(String mode) {
        GraphQL graphQL = tracedGraphQL(mode, new TracingInstrumentation(
                TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(false)));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("tracing-can-omit-introspection-resolvers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__typename", "QueryType"));
        assertThat(resolvers(trace(result))).isEmpty();
    }

    @Test
    public void instrumentationCanReplaceTheDocumentAndItsVariables() {
        String query = DOCUMENTS.text("instrumentation-can-replace-the-document-and-its-variables-query");
        String replacement = DOCUMENTS.text("instrumentation-can-replace-the-document-and-its-variables-query-2");
        ReplaceOperationInput instrumentation = new ReplaceOperationInput(
                Parser.parse(replacement), Map.of("id", "1001"));
        GraphQL graphQL = ContractSchema.graphQLBuilder(QUERY_SCHEMA, personWiring()).instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(Map.of("id", "1000")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("person", Map.of("id", "1001", "name", "person-1001")));
        assertThat(AstPrinter.printAstCompact(instrumentation.getOriginal().getDocument()))
                .isEqualTo(AstPrinter.printAstCompact(Parser.parse(query)));
        assertThat(instrumentation.getOriginal().getVariables()).containsExactlyEntriesOf(Map.of("id", "1000"));
    }

    @Test
    public void deprecatedCreateStateStillSuppliesTheExecutionResultCallback() {
        GraphQL graphQL = ContractSchema.graphQLBuilder(QUERY_SCHEMA, personWiring())
                .instrumentation(new ResponseStateInstrumentation("legacyState")).build();
        ExecutionInput input = personRequest();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("person", Map.of("id", "1001")));
        assertThat(result.getExtensions()).containsExactlyEntriesOf(Map.of("legacyState", true));
    }

    @Test
    public void executionWaitsForAsynchronousInstrumentationState() {
        CompletableFuture<Void> stateGate = new CompletableFuture<>();
        AsyncResponseStateInstrumentation instrumentation = new AsyncResponseStateInstrumentation("state", stateGate);
        GraphQL graphQL = ContractSchema.graphQLBuilder(QUERY_SCHEMA, personWiring()).instrumentation(instrumentation).build();
        ExecutionInput input = personRequest();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending.isDone()).isFalse();
        assertThat(instrumentation.getStateCreations()).isEqualTo(1);
        stateGate.complete(null);
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("person", Map.of("id", "1001")));
        assertThat(result.getExtensions()).containsExactlyEntriesOf(Map.of("state", true));
    }

    @Test
    public void chainedAsynchronousStateRemainsSeparateForEachInstrumentation() {
        CompletableFuture<Void> firstGate = new CompletableFuture<>();
        CompletableFuture<Void> secondGate = new CompletableFuture<>();
        AsyncResponseStateInstrumentation first = new AsyncResponseStateInstrumentation("first", firstGate);
        AsyncResponseStateInstrumentation second = new AsyncResponseStateInstrumentation("second", secondGate);
        GraphQL graphQL = ContractSchema.graphQLBuilder(QUERY_SCHEMA, personWiring())
                .instrumentation(new ChainedInstrumentation(List.of(first, second))).build();
        ExecutionInput input = personRequest();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);
        secondGate.complete(null);

        assertThat(pending.isDone()).isFalse();
        assertThat(first.getStateCreations()).isEqualTo(1);
        assertThat(second.getStateCreations()).isEqualTo(1);
        firstGate.complete(null);
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("person", Map.of("id", "1001")));
        assertThat(result.getExtensions()).isEqualTo(Map.of("first", true, "second", true));
    }

    @Test
    public void instrumentationReceivesTheWholeExecutionLifecycleAndFetcherMetadata() {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation();
        GraphQL graphQL = traceBuilder("parallel", trace, new StaticDataFetcher(HERO_SOURCE)).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("id", "2001")));
        assertThat(trace.getCalls()).containsExactlyElementsOf(heroLifecycle());
        assertThat(trace.getFetchers()).containsExactly(StaticDataFetcher.class, SingletonPropertyDataFetcher.class);
        assertHeroFetches(trace);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fetchFailureModes")
    public void fieldFetchInstrumentationReceivesFailuresAndHandledErrors(String mode) {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation("", "hero");
        GraphQL.Builder graphQLBuilder = traceBuilder("parallel", trace);
        if ("custom handler".equals(mode)) {
            graphQLBuilder.queryExecutionStrategy(new AsyncExecutionStrategy(parameters ->
                    CompletableFuture.completedFuture(DataFetcherExceptionHandlerResult.newResult(
                            GraphqlErrorBuilder.newError()
                                    .message("Handled " + parameters.getException().getMessage())
                                    .errorType(ErrorType.DataFetchingException).path(parameters.getPath()).build()).build())));
        }
        GraphQL graphQL = graphQLBuilder.build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Map<String, Object>>getData()).containsEntry("hero", null);
        assertThat(trace.getFailures()).singleElement().satisfies(failure -> assertThat(failure).hasMessage("DF BANG!"));
        assertThat(trace.getCalls()).containsSubsequence("start:fetch-hero", "dispatch:fetch-hero",
                "handled:fetch-hero", "end:fetch-hero");
        String errorMessage = "custom handler".equals(mode) ? "Handled DF BANG!" : "Exception while fetching data (/hero) : DF BANG!";
        assertThat(trace.getHandled()).containsExactly(errorMessage);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo(errorMessage);
            assertThat(error.getPath()).containsExactly("hero");
        });
    }

    @Test
    public void instrumentationObservesBothAliasedObjectExecutions() {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation();
        GraphQL graphQL = tracedGraphQL("parallel", trace);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-observes-both-aliased-object-executions-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("artoo", Map.of("id", "2001"), "r2d2", Map.of("name", "R2-D2")));
        assertThat(trace.getObjectPaths()).containsExactly(List.of("artoo"), List.of("r2d2"));
        assertThat(trace.getCalls()).containsOnlyOnce("start:execution-strategy");
        assertThat(trace.getCalls().stream().filter("start:execute-object"::equals)).hasSize(2);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("traceChainModes")
    public void chainedInstrumentationKeepsEachCallbackAndStateSeparate(String mode) {
        OperationTraceInstrumentation first = new OperationTraceInstrumentation();
        OperationTraceInstrumentation middle = new OperationTraceInstrumentation(
                "missing validation context".equals(mode) ? "validation" : "", "");
        OperationTraceInstrumentation last = new OperationTraceInstrumentation();
        ChainedInstrumentation chain = new ChainedInstrumentation(List.of(first, middle, new SimplePerformantInstrumentation(), last));
        GraphQL graphQL = tracedGraphQL("parallel", chain);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("id", "2001")));
        assertThat(chain.getInstrumentations()).hasSize(4);
        assertThat(first.getCalls()).containsExactlyElementsOf(heroLifecycle());
        assertThat(last.getCalls()).containsExactlyElementsOf(heroLifecycle());
        List<String> expectedMiddle = "missing validation context".equals(mode)
                ? heroLifecycle().stream().filter(event -> !event.endsWith(":validation")).toList() : heroLifecycle();
        assertThat(middle.getCalls()).containsExactlyElementsOf(expectedMiddle);
        assertHeroFetches(first);
        assertHeroFetches(middle);
        assertHeroFetches(last);
    }

    @Test
    public void eachInstrumentationInAChainReceivesTheHandledFetcherError() {
        OperationTraceInstrumentation first = new OperationTraceInstrumentation("", "id");
        OperationTraceInstrumentation middle = new OperationTraceInstrumentation();
        OperationTraceInstrumentation last = new OperationTraceInstrumentation();
        ChainedInstrumentation chain = new ChainedInstrumentation(List.of(first, middle, new SimplePerformantInstrumentation(), last));
        GraphQL graphQL = tracedGraphQL("parallel", chain);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Map<String, Object>>getData()).containsEntry("hero", null);
        String message = "Exception while fetching data (/hero/id) : DF BANG!";
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getMessage()).isEqualTo(message));
        assertThat(chain.getInstrumentations()).hasSize(4);
        assertThat(List.of(first, middle, last)).allSatisfy(trace -> {
            assertThat(trace.getCalls()).containsSubsequence("start:fetch-id", "dispatch:fetch-id", "handled:fetch-id", "end:fetch-id");
            assertThat(trace.getHandled()).containsExactly(message);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyAndSingleChains")
    public void emptyAndSingleInstrumentationChainsAllowExecution(String mode) {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation();
        List<Instrumentation> instrumentations = "single".equals(mode) ? List.of(trace) : List.of();
        GraphQL graphQL = tracedGraphQL("parallel", new ChainedInstrumentation(instrumentations));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("id", "2001")));
        if ("single".equals(mode)) {
            assertThat(trace.getCalls()).containsExactlyElementsOf(heroLifecycle());
            assertHeroFetches(trace);
        }
    }

    @Test
    public void nullExecutionContextForOneInstrumentationDoesNotSuppressOtherCallbacks() {
        OperationTraceInstrumentation nullableTrace = new OperationTraceInstrumentation("execution", "");
        OperationTraceInstrumentation ordinaryTrace = new OperationTraceInstrumentation();
        GraphQL graphQL = tracedGraphQL("parallel", new ChainedInstrumentation(List.of(nullableTrace, ordinaryTrace)));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("id", "2001")));
        assertThat(ordinaryTrace.getCalls()).containsExactlyElementsOf(heroLifecycle());
        assertThat(nullableTrace.getCalls()).containsExactlyElementsOf(heroLifecycle().stream()
                .filter(event -> !event.equals("dispatch:execution") && !event.equals("end:execution")).toList());
    }

    @Test
    public void aNoContextChainStartsEveryInstrumentationWithoutCallingReturnedContexts() {
        OperationTraceInstrumentation first = new OperationTraceInstrumentation();
        OperationTraceInstrumentation second = new OperationTraceInstrumentation();
        OperationTraceInstrumentation last = new OperationTraceInstrumentation();
        GraphQL graphQL = tracedGraphQL("parallel", new NoContextChainedInstrumentation(List.of(first, second, last)));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-receives-the-whole-execution-lifecycle-and-fetcher-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", Map.of("id", "2001")));
        List<String> starts = heroLifecycle().stream().filter(event -> event.startsWith("start:")).toList();
        assertThat(List.of(first, second, last)).allSatisfy(trace -> {
            assertThat(trace.getCalls()).containsExactlyElementsOf(starts);
            assertHeroFetches(trace);
        });
    }

    @Test
    public void anInstrumentationCanReturnNullForEveryOperationPhase() {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation("all", "");
        GraphQL graphQL = ContractSchema.graphQLBuilder(QUERY_SCHEMA, personWiring()).instrumentation(trace).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-document-and-its-variables-query-2"))
                .variables(Map.of("id", "1001")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("person", Map.of("id", "1001", "name", "person-1001")));
        assertThat(trace.getCalls()).containsExactly(
                "start:execution", "start:parse", "start:validation", "start:execute-operation", "start:execution-strategy",
                "start:field-person", "start:fetch-person", "start:complete-person", "start:execute-object",
                "start:field-id", "start:fetch-id", "start:complete-id", "start:field-name", "start:fetch-name", "start:complete-name");
    }

    @Test
    public void deferredFetchInstrumentationEndsWithTheReactivePublisher() {
        OperationTraceInstrumentation trace = new OperationTraceInstrumentation();
        GraphQL graphQL = tracedGraphQL("parallel", trace);
        ExecutionInput.Builder request = ExecutionInput.newExecutionInput(DOCUMENTS.text("deferred-fetch-instrumentation-ends-with-the-reactive-publisher-query"));
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        assertThat(result.toSpecification()).isEqualTo(Map.of("data", Map.of("hero", Map.of("id", "2001")), "hasNext", true));
        assertThat(trace.getCalls()).containsSubsequence("end:execution-strategy", "end:execute-operation",
                "start:reactive-results-defer", "end:execution");
        assertThat(trace.getCalls()).doesNotContain("start:deferred-field-name", "end:reactive-results-defer");
        IncrementalExecutionResult incremental = (IncrementalExecutionResult) result;
        List<DelayedIncrementalPartialResult> patches = CollectingSubscriber.collect(incremental.getIncrementalItemPublisher());

        assertThat(patches).singleElement().extracting(DelayedIncrementalPartialResult::toSpecification).isEqualTo(
                Map.of("hasNext", false, "incremental", List.of(
                        Map.of("label", "name", "path", List.of("hero"), "data", Map.of("name", "R2-D2")))));
        List<String> expected = new ArrayList<>(heroLifecycle().stream().filter(event -> !event.startsWith("dispatch:")).toList());
        expected.add(expected.size() - 1, "start:reactive-results-defer");
        expected.addAll(List.of("start:deferred-field-name", "start:field-name", "start:fetch-name", "end:fetch-name",
                "start:complete-name", "end:complete-name", "end:field-name", "end:deferred-field-name", "end:reactive-results-defer"));
        assertThat(trace.getCalls().stream().filter(event -> !event.startsWith("dispatch:")))
                .containsExactlyElementsOf(expected);
    }

    @Test
    public void executionAdaptsTheDeprecatedFieldFetchCallback() {
        LegacyFieldFetchInstrumentation instrumentation = new LegacyFieldFetchInstrumentation();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("execution-adapts-the-deprecated-field-fetch-callback-schema"),
                        RuntimeWiring.newRuntimeWiring().build())
                .instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-adapts-the-deprecated-field-fetch-callback-query")).root(Map.of("echo", "value")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "value"));
        assertThat(instrumentation.getCalls()).containsExactly("dispatch:echo", "end:echo");
    }

    @Test
    public void fieldCallbacksReceiveDefinitionsBeforeTheirStepInfoIsMaterialized() throws ReflectiveOperationException {
        OperationTraceInstrumentation instrumentation = new OperationTraceInstrumentation();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("field-callbacks-receive-definitions-before-their-step-info-is-materialized-schema"), RuntimeWiring.newRuntimeWiring().build()).instrumentation(instrumentation).build();
        Map<String, Object> hero = Map.of("name", "Luke", "friends", List.of(Map.of("name", "Han")));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-callbacks-receive-definitions-before-their-step-info-is-materialized-query"))
                .root(Map.of("hero", hero)).build();
        Field eagerDefinition = InstrumentationFieldParameters.class.getDeclaredField("fieldDefinition");
        eagerDefinition.setAccessible(true);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("hero", hero));
        assertThat(instrumentation.getFieldExecutions()).hasSize(4).allSatisfy(parameters -> {
            assertThat(eagerDefinition.get(parameters)).isSameAs(parameters.getField());
            assertThat(parameters.getExecutionStepInfo().getFieldDefinition()).isSameAs(parameters.getField());
        });
        assertThat(instrumentation.getFetches()).hasSize(4).allSatisfy(parameters -> {
            assertThat(eagerDefinition.get(parameters)).isSameAs(parameters.getField());
            assertThat(GraphQLTypeUtil.isLeaf(parameters.getField().getType())).isEqualTo(
                    parameters.getField().getName().equals("name"));
        });
    }

    private static List<String> fetchFailureModes() {
        return List.of("default handler", "custom handler");
    }

    private static List<String> traceChainModes() {
        return List.of("all contexts", "missing validation context");
    }

    private static List<String> emptyAndSingleChains() {
        return List.of("empty", "single");
    }

    private static List<String> heroLifecycle() {
        return List.of(
                "start:execution", "dispatch:execution",
                "start:parse", "dispatch:parse", "end:parse",
                "start:validation", "dispatch:validation", "end:validation",
                "start:execute-operation", "start:execution-strategy",
                "start:field-hero", "start:fetch-hero", "dispatch:fetch-hero", "end:fetch-hero", "start:complete-hero",
                "start:execute-object",
                "start:field-id", "start:fetch-id", "dispatch:fetch-id", "end:fetch-id", "start:complete-id",
                "dispatch:complete-id", "end:complete-id", "dispatch:field-id", "end:field-id",
                "dispatch:execute-object", "end:execute-object", "dispatch:complete-hero", "end:complete-hero",
                "dispatch:field-hero", "end:field-hero", "dispatch:execution-strategy", "end:execution-strategy",
                "dispatch:execute-operation", "end:execute-operation", "end:execution");
    }

    private static void assertHeroFetches(OperationTraceInstrumentation trace) {
        var fields = trace.getFetches();
        assertThat(fields).hasSize(2);
        var hero = fields.get(0).getExecutionStepInfo();
        var id = fields.get(1).getExecutionStepInfo();
        assertThat(hero.getFieldDefinition().getName()).isEqualTo("hero");
        assertThat(hero.getPath().toList()).containsExactly("hero");
        assertThat(GraphQLTypeUtil.simplePrint(hero.getUnwrappedNonNullType())).isEqualTo("Character");
        assertThat(hero.isNonNullType()).isFalse();
        assertThat(id.getFieldDefinition().getName()).isEqualTo("id");
        assertThat(id.getPath().toList()).containsExactly("hero", "id");
        assertThat(GraphQLTypeUtil.simplePrint(id.getUnwrappedNonNullType())).isEqualTo("String");
        assertThat(id.isNonNullType()).isTrue();
    }

    private static List<String> executionModes() {
        return List.of("parallel", "serial");
    }

    private static GraphQL tracedGraphQL(String mode, Instrumentation instrumentation) {
        return traceBuilder(mode, instrumentation).build();
    }

    private static GraphQL.Builder traceBuilder(String mode, Instrumentation instrumentation) {
        return traceBuilder(mode, instrumentation, environment -> HERO_SOURCE);
    }

    private static GraphQL.Builder traceBuilder(String mode, Instrumentation instrumentation, DataFetcher<?> hero) {
        ExecutionStrategy strategy = mode.equals("serial") ? new AsyncSerialExecutionStrategy() : new AsyncExecutionStrategy();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("QueryType", root -> root.dataFetcher("hero", hero))
                .type("Character", character -> character.typeResolver(environment -> environment.getSchema().getObjectType("Droid")))
                .build();
        return ContractSchema.graphQLBuilder(TRACING_SCHEMA, wiring).queryExecutionStrategy(strategy)
                .instrumentation(instrumentation);
    }

    private static RuntimeWiring personWiring() {
        return RuntimeWiring.newRuntimeWiring().type("Query", root -> root.dataFetcher("person", environment -> {
            String id = environment.getArgument("id");
            return Map.of("id", id, "name", "person-" + id);
        })).build();
    }

    private static ExecutionInput personRequest() {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("instrumentation-can-replace-the-document-and-its-variables-query"))
                .variables(Map.of("id", "1001")).build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> trace(ExecutionResult result) {
        assertThat(result.getExtensions()).containsOnlyKeys("tracing");
        assertThat(result.toSpecification()).containsEntry("extensions", result.getExtensions());
        Map<String, Object> trace = (Map<String, Object>) result.getExtensions().get("tracing");
        assertThat(((Number) trace.get("version")).longValue()).isEqualTo(1L);
        assertThat(Instant.parse((String) trace.get("endTime"))).isAfterOrEqualTo(Instant.parse((String) trace.get("startTime")));
        positiveNumber(trace, "duration");
        return trace;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> trace, String name) {
        return (Map<String, Object>) trace.get(name);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> resolvers(Map<String, Object> trace) {
        return (List<Map<String, Object>>) section(trace, "execution").get("resolvers");
    }

    private static void assertResolver(Map<String, Object> resolver, String field, List<String> path, String parent, String type) {
        assertThat(resolver).containsEntry("fieldName", field).containsEntry("path", path)
                .containsEntry("parentType", parent).containsEntry("returnType", type);
        positiveNumber(resolver, "startOffset");
        positiveNumber(resolver, "duration");
    }

    private static long positiveNumber(Map<String, Object> section, String key) {
        long value = ((Number) section.get(key)).longValue();
        assertThat(value).as(key).isPositive();
        return value;
    }
}

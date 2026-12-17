package graphql.contract.execution;

import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.contract.helper.ArgumentCoercionFetchInstrumentation;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.FixtureLightDataFetcher;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.TrackingArgumentCoercing;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.NonNullableValueCoercedAsNullException;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.SourceLocation;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLScalarType;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class ArgumentCoercionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/argument-coercion-documents.yaml");

    private static final String VARIABLE_WITH_DEFAULT = "($v: String = \"default\")";
    private static final Map<String, Object> NULL_VARIABLE = singletonMap("v", null);
    private static final String SCHEMA = DOCUMENTS.text("schema");

    @ParameterizedTest(name = "{0} {2} (reads argument={1})")
    @MethodSource("nullableArgumentPaths")
    public void resolvesRequiredArgumentValuesBeforeCallingTheFetcher(
            String operation, boolean readsArguments, String argumentType, String literal) {
        AtomicInteger fetches = new AtomicInteger();
        DataFetcher<String> fetcher = environment -> {
            fetches.incrementAndGet();
            return readsArguments ? environment.getArgument("arg") : "unexpected";
        };
        GraphQL graphQL = inputSchema(argumentType, "String", fetcher).build();
        String query = operation + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("resolves-required-argument-values-before-calling-the-fetcher-query") + literal + DOCUMENTS.text("resolves-required-argument-values-before-calling-the-fetcher-query-2");
        ExecutionInput input = nullVariableRequest(query).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(result.<Map<String, Object>>getData()).containsOnlyKeys("alias", "good")
                .containsEntry("alias", null).containsEntry("good", "good");
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertCoercionError(error, List.of("alias"));
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, query.indexOf("alias:") + 1));
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"query", "mutation"})
    public void argumentFailureBubblesThroughANonNullResult(String operation) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = inputSchema("[String!]!", "String!", unexpectedFetcher(fetches)).build();
        ExecutionInput input = nullVariableRequest(operation + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("argument-failure-bubbles-through-a-non-null-result-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertCoercionError(error, List.of("alias")));
    }

    @ParameterizedTest(name = "{0} fetcher")
    @ValueSource(strings = {"light", "property"})
    public void lightAndPropertyFetchersCannotBypassArgumentCoercion(String kind) {
        AtomicInteger fetches = new AtomicInteger();
        DataFetcher<String> fetcher = kind.equals("light")
                ? new FixtureLightDataFetcher<>(unexpectedFetcher(fetches))
                : PropertyDataFetcher.fetching(source -> {
                    fetches.incrementAndGet();
                    return "unexpected";
                });
        GraphQL graphQL = inputSchema("String! = \"fallback\"", "String", fetcher).build();
        ExecutionInput input = nullVariableRequest(DOCUMENTS.text("light-and-property-fetchers-cannot-bypass-argument-coercion-query"))
                .root(Map.of("f", "unexpected")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(result.<Object>getData()).isEqualTo(singletonMap("alias", null));
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertCoercionError(error, List.of("alias")));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"String", "String!"})
    public void argumentFailureRespectsSerialMutationExecution(String resultType) {
        List<String> calls = new ArrayList<>();
        DataFetcher<String> failing = environment -> {
            calls.add("invalid");
            return "unexpected";
        };
        DataFetcher<String> good = environment -> {
            calls.add(environment.getField().getResultKey());
            return "good";
        };
        GraphQL graphQL = inputSchema("[String!]!", resultType, failing, good).build();
        ExecutionInput input = nullVariableRequest(
                "mutation" + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("argument-failure-respects-serial-mutation-execution-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().satisfies(error -> assertCoercionError(error, List.of("invalid")));
        if (resultType.endsWith("!")) {
            assertThat(calls).containsExactly("before");
            assertThat(result.<Object>getData()).isNull();
            return;
        }
        assertThat(calls).containsExactly("before", "after");
        assertThat(result.<Map<String, Object>>getData()).containsOnlyKeys("before", "invalid", "after")
                .containsEntry("before", "good").containsEntry("invalid", null).containsEntry("after", "good");
    }

    @ParameterizedTest(name = "{0} (reads argument={1})")
    @MethodSource("subscriptionVariables")
    public void coercesSubscriptionArgumentsBeforeCallingTheSource(
            String scenario, boolean readsArguments, Map<String, Object> variables, String expected) {
        AtomicInteger fetches = new AtomicInteger();
        List<Object> arguments = new ArrayList<>();
        Flow.Publisher<String> publisher = subscriber -> { };
        DataFetcher<Flow.Publisher<String>> fetcher = environment -> {
            fetches.incrementAndGet();
            if (readsArguments) {
                arguments.add(environment.getArgument("arg"));
            }
            return publisher;
        };
        GraphQL graphQL = inputSchema("[String!]!", "String", fetcher).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(
                        DOCUMENTS.text("coerces-subscription-arguments-before-calling-the-source-query") + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("argument-failure-bubbles-through-a-non-null-result-query"))
                .variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        if (expected == null) {
            assertThat(fetches).hasValue(0);
            assertThat(result.<Object>getData()).isNull();
            assertThat(result.getErrors()).singleElement().satisfies(error -> assertCoercionError(error, List.of("alias")));
            return;
        }
        assertThat(fetches).hasValue(1);
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.<Object>getData()).isInstanceOf(Publisher.class);
        assertThat(arguments).isEqualTo(readsArguments ? List.of(List.of(expected)) : List.of());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validArgumentVariables")
    public void resolvesDefaultAndSuppliedArgumentsBeforeFetching(
            String scenario, Map<String, Object> variables, String expected) {
        List<Object> arguments = new ArrayList<>();
        GraphQL graphQL = inputSchema("String! = \"fallback\"", "String", environment -> {
            arguments.add(environment.getArgument("arg"));
            return "resolved";
        }).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("resolves-default-and-supplied-arguments-before-fetching-query"))
                .variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "resolved"));
        assertThat(arguments).containsExactly(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonExecutedSelections")
    public void onlyExecutedFieldsCoerceArguments(String scenario, String selection, Map<String, Object> expected) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = inputSchema("[String!]!", "String", unexpectedFetcher(fetches)).build();
        ExecutionInput input = nullVariableRequest(DOCUMENTS.text("selection-with-default-variable-query").formatted(VARIABLE_WITH_DEFAULT, selection)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void argumentFailuresInListElementsUseIndexedResponsePaths() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = inputSchema("[String!]!", "String", unexpectedFetcher(fetches)).build();
        ExecutionInput input = nullVariableRequest(DOCUMENTS.text("argument-failures-in-list-elements-use-indexed-response-paths-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        List<Map<String, Object>> nodes = result.<Map<String, List<Map<String, Object>>>>getData().get("nodes");
        assertThat(nodes).hasSize(2).allSatisfy(node -> assertThat(node).containsOnlyKeys("alias", "good")
                .containsEntry("alias", null).containsEntry("good", "good"));
        assertThat(result.getErrors()).satisfiesExactly(
                error -> assertCoercionError(error, List.of("nodes", 0, "alias")),
                error -> assertCoercionError(error, List.of("nodes", 1, "alias")));
    }

    @Test
    public void deferredArgumentFailuresAreReportedInThePatch() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = inputSchema("[String!]!", "String", unexpectedFetcher(fetches)).build();
        ExecutionInput.Builder request = nullVariableRequest(DOCUMENTS.text("deferred-argument-failures-are-reported-in-the-patch-query"));
        GraphQL.unusualConfiguration(request).incrementalSupport().enableIncrementalSupport(true);
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("good", "good"));
        assertThat(result).isInstanceOf(IncrementalExecutionResult.class);
        IncrementalExecutionResult initial = (IncrementalExecutionResult) result;
        assertThat(initial.hasNext()).isTrue();
        List<DelayedIncrementalPartialResult> patches = CollectingSubscriber.collect(initial.getIncrementalItemPublisher());
        assertThat(patches).flatExtracting(DelayedIncrementalPartialResult::getIncremental).singleElement()
                .isInstanceOfSatisfying(DeferPayload.class, patch -> {
                    assertThat(patch.<Object>getData()).isEqualTo(singletonMap("alias", null));
                    assertThat(patch.getErrors()).singleElement()
                            .satisfies(error -> assertCoercionError(error, List.of("alias")));
                });
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void repeatedReadsOfAnArgumentReuseItsCoercedValue() {
        List<String> events = new ArrayList<>();
        List<Object> received = new ArrayList<>();
        GraphQL graphQL = scalarGraphQL(new TrackingArgumentCoercing(events, false), environment -> {
            events.add("resolve");
            received.add(environment.getArgument("arg"));
            received.add(environment.getArguments());
            received.add(environment.getExecutionStepInfo().getArguments());
            return "resolved";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("repeated-reads-of-an-argument-reuse-its-coerced-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "resolved"));
        assertThat(events).containsExactly("coerce", "resolve");
        assertThat(received).containsExactly("coerced", Map.of("arg", "coerced"), Map.of("arg", "coerced"));
    }

    @Test
    public void runtimeScalarCoercionFailuresPreventResolverInvocation() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = scalarGraphQL(new TrackingArgumentCoercing(new ArrayList<>(), true),
                unexpectedFetcher(fetches));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("repeated-reads-of-an-argument-reuse-its-coerced-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(result.<Object>getData()).isEqualTo(singletonMap("f", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getException()).isInstanceOf(CoercingParseLiteralException.class);
            assertThat(error.getPath()).containsExactly("f");
        });
    }

    @Test
    public void argumentFailureCompletesFetchInstrumentationAndUsesTheExceptionHandler() {
        AtomicInteger fetches = new AtomicInteger();
        List<Throwable> handled = new ArrayList<>();
        ArgumentCoercionFetchInstrumentation instrumentation = new ArgumentCoercionFetchInstrumentation();
        GraphQL graphQL = inputSchema("[String!]!", "String", unexpectedFetcher(fetches))
                .instrumentation(instrumentation)
                .defaultDataFetcherExceptionHandler(parameters -> {
                    handled.add(parameters.getException());
                    GraphQLError error = GraphqlErrorBuilder.newError(parameters.getDataFetchingEnvironment())
                            .message("handled coercion error").build();
                    return CompletableFuture.completedFuture(DataFetcherExceptionHandlerResult.newResult(error).build());
                }).build();
        ExecutionInput input = nullVariableRequest("query" + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("argument-failure-completes-fetch-instrumentation-and-uses-the-exception-handler-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(instrumentation.getEvents()).containsExactly("dispatched", "fetched", "handled", "completed");
        assertThat(handled).singleElement().isInstanceOf(NonNullableValueCoercedAsNullException.class);
        assertThat(result.<Object>getData()).isEqualTo(singletonMap("f", null));
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo("handled coercion error");
            assertThat(error.getPath()).containsExactly("f");
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"default", "chaining", "exhausted"})
    public void argumentFailureDoesNotPreventSiblingDataLoaderDispatch(String mode) {
        AtomicInteger fetches = new AtomicInteger();
        List<List<String>> batches = new ArrayList<>();
        DataLoaderRegistry registry = new DataLoaderRegistry().register("values", DataLoaderFactory.<String, String>newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.completedFuture(keys);
        }));
        GraphQL graphQL = inputSchema("[String!]!", "String", unexpectedFetcher(fetches),
                environment -> environment.<String, String>getDataLoader("values").load("loaded")).build();
        ExecutionInput.Builder request = nullVariableRequest("query" + VARIABLE_WITH_DEFAULT + DOCUMENTS.text("argument-failure-does-not-prevent-sibling-data-loader-dispatch-query"))
                .dataLoaderRegistry(registry);
        GraphQL.unusualConfiguration(request).dataloaderConfig()
                .enableDataLoaderChaining(mode.equals("chaining"))
                .enableDataLoaderExhaustedDispatching(mode.equals("exhausted"));
        ExecutionInput input = request.build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(fetches).hasValue(0);
        assertThat(result.<Map<String, Object>>getData()).containsOnlyKeys("f", "good")
                .containsEntry("f", null).containsEntry("good", "loaded");
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertCoercionError(error, List.of("f")));
        assertThat(batches).containsExactly(List.of("loaded"));
    }

    private static Stream<Arguments> nullableArgumentPaths() {
        return Stream.of(
                List.of("String!", DOCUMENTS.text("nullable-argument-paths-argument-value")),
                List.of("[String!]!", DOCUMENTS.text("nullable-argument-paths-argument-value-2")),
                List.of("RequiredInput", DOCUMENTS.text("nullable-argument-paths-query")),
                List.of("ListInput", DOCUMENTS.text("nullable-argument-paths-query-2")),
                List.of("[[String!]!]!", DOCUMENTS.text("nullable-argument-paths-argument-value-3")))
                .flatMap(position -> Stream.of(
                        arguments("query", false, position.get(0), position.get(1)),
                        arguments("mutation", false, position.get(0), position.get(1)),
                        arguments("query", true, position.get(0), position.get(1)),
                        arguments("mutation", true, position.get(0), position.get(1))));
    }

    private static Stream<Arguments> subscriptionVariables() {
        return Stream.of(
                arguments("explicit null", false, NULL_VARIABLE, null),
                arguments("explicit null", true, NULL_VARIABLE, null),
                arguments("omitted", false, Map.of(), "default"),
                arguments("omitted", true, Map.of(), "default"),
                arguments("supplied", false, Map.of("v", "valid"), "valid"),
                arguments("supplied", true, Map.of("v", "valid"), "valid"));
    }

    private static Stream<Arguments> validArgumentVariables() {
        return Stream.of(
                arguments("omitted", Map.of(), "fallback"),
                arguments("supplied", Map.of("v", "valid"), "valid"));
    }

    private static Stream<Arguments> nonExecutedSelections() {
        return Stream.of(
                arguments("skipped", DOCUMENTS.text("skipped-field-selection"), Map.of()),
                arguments("excluded", DOCUMENTS.text("excluded-field-selection"), Map.of()),
                arguments("missing parent", DOCUMENTS.text("absent-parent-selection"), singletonMap("absent", null)));
    }

    private static GraphQL.Builder inputSchema(String argumentType, String resultType, DataFetcher<?> fetcher) {
        return inputSchema(argumentType, resultType, fetcher, environment -> "good");
    }

    private static GraphQL.Builder inputSchema(String argumentType, String resultType, DataFetcher<?> fetcher,
                                                 DataFetcher<?> good) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("f", fetcher).dataFetcher("good", good)
                        .dataFetcher("nodes", environment -> List.of(Map.of(), Map.of())))
                .type("Mutation", mutation -> mutation.dataFetcher("f", fetcher).dataFetcher("good", good))
                .type("Subscription", subscription -> subscription.dataFetcher("f", fetcher))
                .type("Child", child -> child.dataFetcher("f", fetcher).dataFetcher("good", good)).build();
        return ContractSchema.graphQLBuilder(SCHEMA.formatted(argumentType, resultType), wiring);
    }

    private static GraphQL scalarGraphQL(TrackingArgumentCoercing coercing, DataFetcher<?> fetcher) {
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("Custom").coercing(coercing).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar)
                .type("Query", query -> query.dataFetcher("f", fetcher)).build();
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("scalar-graph-ql-schema"), wiring)
                .preparsedDocumentProvider((input, parseAndValidate) -> {
                    var entry = parseAndValidate.apply(input);
                    coercing.beginExecution();
                    return CompletableFuture.completedFuture(entry);
                }).build();
    }

    private static ExecutionInput.Builder nullVariableRequest(String query) {
        return ExecutionInput.newExecutionInput(query).variables(NULL_VARIABLE);
    }

    private static DataFetcher<String> unexpectedFetcher(AtomicInteger fetches) {
        return environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        };
    }

    private static void assertCoercionError(GraphQLError error, List<?> path) {
        assertThat(error).isInstanceOfSatisfying(ExceptionWhileDataFetching.class, fetchingError -> {
            assertThat(fetchingError.getException()).isInstanceOf(NonNullableValueCoercedAsNullException.class);
            assertThat(fetchingError.getPath()).isEqualTo(path);
        });
    }
}

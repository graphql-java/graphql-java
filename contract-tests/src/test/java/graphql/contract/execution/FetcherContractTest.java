package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ParseCountingInstrumentation;
import graphql.contract.helper.PropertyFetcherBean;
import graphql.contract.helper.StripHtmlInputWiring;
import graphql.contract.helper.ThrowingOutputList;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.DataFetcherResult;
import graphql.execution.ExecutionId;
import graphql.execution.NonNullableFieldWasNullError;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class FetcherContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/fetcher-documents.yaml");

    @ParameterizedTest(name = "{0}")
    @MethodSource("beanPropertyCases")
    public void readsBeanPropertiesThroughBothFetcherPaths(String scenario, String field, String type,
            boolean singleton, Object expected) {
        DataFetcher<?> property = singleton ? SingletonPropertyDataFetcher.singleton() : PropertyDataFetcher.fetching(field);
        DataFetcher<?> wrapper = property::get;
        String schema = DOCUMENTS.text("bean-property-schema-template").formatted(field, type);
        GraphQL lightFetcher = ContractSchema.graphQL(schema, rootField(field, property));
        GraphQL fullFetcher = ContractSchema.graphQL(schema, rootField(field, wrapper));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("bean-property-query-template").formatted(field))
                .root(new PropertyFetcherBean()).build();

        ExecutionResult light = lightFetcher.execute(input);
        ExecutionResult full = fullFetcher.execute(input);

        assertSuccessfulData(light, Map.of(field, expected));
        assertSuccessfulData(full, Map.of(field, expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"async", "serial"})
    public void dataFetcherResultsPassLocalContextAlongThePath(String strategy) {
        String schema = DOCUMENTS.text("data-fetcher-results-pass-local-context-along-the-path-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("first", env -> appendContext(env, false)))
                .type("Level1", type -> type.dataFetcher("second", env -> appendContext(env, false)))
                .type("Level2", type -> type.dataFetcher("third", env -> appendContext(env, false)))
                .type("Level3", type -> type.dataFetcher("skip", env -> appendContext(env, true)))
                .type("Level4", type -> type.dataFetcher("fourth", env -> appendContext(env, false)))
                .build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(schema, wiring)
                .queryExecutionStrategy(strategy.equals("serial") ? new AsyncSerialExecutionStrategy() : new AsyncExecutionStrategy())
                .build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("data-fetcher-results-pass-local-context-along-the-path-query"))
                .root("").graphQLContext(Map.of("key", 1)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("first", Map.of("second", Map.of("third", Map.of("skip", Map.of("fourth", "1,2,3,4,4,"))))));
    }

    @Test
    public void requestMetadataIsVisibleToTheFetcher() {
        String schema = DOCUMENTS.text("request-metadata-is-visible-to-the-fetcher-schema");
        GraphQL graphQL = ContractSchema.graphQL(schema, rootField("fetch", environment ->
                "locale=" + environment.getLocale().getDisplayName(Locale.ENGLISH)
                        + ", executionId=" + environment.getExecutionId()
                        + ", graphqlContext=" + environment.getGraphQlContext().get("a")));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-metadata-is-visible-to-the-fetcher-query"))
                .locale(Locale.GERMAN).executionId(ExecutionId.from("ID123")).build();
        input.getGraphQLContext().putAll(Map.of("a", "b"));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("fetch", "locale=German, executionId=ID123, graphqlContext=b"));
    }

    @Test
    public void requestContextCanBeUpdatedAfterBuildingTheInput() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("request-context-can-be-updated-after-building-the-input-schema"),
                rootField("field", environment -> environment.getGraphQlContext().get("ctx1")));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-context-can-be-updated-after-building-the-input-query")).build();
        input.getGraphQLContext().putAll(Map.of("ctx1", "ctx1value"));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", "ctx1value"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rootLocalContextCases")
    public void inputLocalContextIsInheritedAcrossFields(String scenario, String operation, String context,
            Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("input-local-context-is-inherited-across-fields-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("context", environment -> environment.getLocalContext())
                        .dataFetcher("nested", environment -> Map.of()))
                .type("Nested", type -> type.dataFetcher("context", environment -> environment.getLocalContext())).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).localContext(context).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @Test
    public void localContextReachesGrandchildrenAfterPassingThroughAList() {
        String schema = DOCUMENTS.text("local-context-reaches-grandchildren-after-passing-through-a-list-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("blog", environment -> DataFetcherResult.newResult()
                        .localContext("BLOG CONTEXT").data(Map.of("name", "some name")).build()))
                .type("Blog", type -> type.dataFetcher("comments", environment -> DataFetcherResult.newResult()
                        .data(List.of(Map.of("title", environment.<String>getLocalContext() + " (comments data fetcher)"))).build()))
                .type("Comment", type -> type.dataFetcher("body", environment ->
                                environment.<String>getLocalContext() + " (comment data fetcher)")
                        .dataFetcher("author", environment -> Map.of()))
                .type("User", type -> type.dataFetcher("username", environment ->
                        environment.<String>getLocalContext() + " (user data fetcher)")).build();
        GraphQL graphQL = ContractSchema.graphQL(schema, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("local-context-reaches-grandchildren-after-passing-through-a-list-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> comment = Map.of("title", "BLOG CONTEXT (comments data fetcher)",
                "body", "BLOG CONTEXT (comment data fetcher)", "author", Map.of("username", "BLOG CONTEXT (user data fetcher)"));
        assertSuccessfulData(result, Map.of("blog", Map.of("name", "some name", "comments", List.of(comment))));
    }

    @Test
    public void listElementsCanCarryIndependentLocalContexts() {
        GraphQL graphQL = listWithContexts();
        List<DataFetcherResult<Object>> items = IntStream.rangeClosed(1, 4)
                .mapToObj(index -> DataFetcherResult.newResult()
                        .data(Map.of("name", "the name " + index)).localContext("the context " + index).build()).toList();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("list-elements-can-carry-independent-local-contexts-query"))
                .root(Map.of("items", items)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("items", List.of(
                Map.of("name", "the name 1", "context", "the context 1"),
                Map.of("name", "the name 2", "context", "the context 2"),
                Map.of("name", "the name 3", "context", "the context 3"),
                Map.of("name", "the name 4", "context", "the context 4"))));
    }

    @Test
    public void checksNullDataFetcherResultsAndPlainNullsInsideNonNullLists() {
        GraphQL graphQL = listWithContexts();
        DataFetcherResult<Object> item = DataFetcherResult.newResult()
                .data(Map.of("name", "the name")).localContext("the context").build();
        DataFetcherResult<Object> nullItem = DataFetcherResult.newResult().data(null).localContext("unused").build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("list-elements-can-carry-independent-local-contexts-query"))
                .root(Map.of("items", Arrays.asList(item, nullItem, null, item))).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).hasOnlyElementsOfType(NonNullableFieldWasNullError.class)
                .extracting(GraphQLError::getPath).containsExactly(List.of("items", 1), List.of("items", 2));
    }

    @Test
    public void executesASimpleQueryPassedAsText() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("executes-a-simple-query-passed-as-text-schema"), rootField("hello", environment -> "world"));

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("executes-a-simple-query-passed-as-text-query"));

        assertSuccessfulData(result, Map.of("hello", "world"));
    }

    @Test
    public void completesASelectionOfObjectFields() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("completes-a-selection-of-object-fields-schema"),
                rootField("simpson", environment -> Map.of("id", "123", "name", "homer")));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("completes-a-selection-of-object-fields-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("simpson", Map.of("id", "123", "name", "homer")));
    }

    @Test
    public void completesALinkedSetAsAnOrderedList() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("completes-a-linked-set-as-an-ordered-list-schema"),
                rootField("set", environment -> new LinkedHashSet<>(List.of("One", "Two"))));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("completes-a-linked-set-as-an-ordered-list-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("set", List.of("One", "Two")));
    }

    @Test
    public void serializesJavaEnumsUsingTheSchemaNames() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("serializes-java-enums-using-the-schema-names-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("serializes-java-enums-using-the-schema-names-query"))
                .root(Map.of("state", Thread.State.NEW, "states", List.of(Thread.State.NEW, Thread.State.RUNNABLE))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("state", "NEW", "states", List.of("NEW", "RUNNABLE")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("conditionalDirectiveCases")
    public void skipAndIncludeDetermineWhetherAFieldIsFetched(String scenario, String document,
            Map<String, Object> variables, boolean queried) {
        AtomicInteger fetched = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("skip-and-include-determine-whether-a-field-is-fetched-schema"),
                rootField("field", environment -> fetched.incrementAndGet()));
        ExecutionInput input = ExecutionInput.newExecutionInput(document).variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, queried ? Map.of("field", 1) : Map.of());
        assertThat(fetched).hasValue(queried ? 1 : 0);
    }

    @Test
    public void directiveWiringCanTransformCoercedArgumentsBeforeFetching() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().directiveWiring(new StripHtmlInputWiring())
                .type("Query", query -> query.dataFetcher("searchProfile", environment ->
                        Map.of("username", environment.<String>getArgument("contains"))))
                .type("Mutation", mutation -> mutation.dataFetcher("signUp", environment -> {
                    Map<String, String> input = environment.getArgument("input");
                    return Map.of("username", input.get("username"));
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("directive-wiring-can-transform-coerced-arguments-before-fetching-schema"), wiring);
        String document = DOCUMENTS.text("directive-wiring-can-transform-coerced-arguments-before-fetching-query");
        ExecutionInput search = ExecutionInput.newExecutionInput(document).operationName("Search").build();
        ExecutionInput signUp = ExecutionInput.newExecutionInput(document).operationName("SignUp").build();

        ExecutionResult searchResult = graphQL.execute(search);
        ExecutionResult signUpResult = graphQL.execute(signUp);

        assertSuccessfulData(searchResult, Map.of("searchProfile", Map.of("username", "someHtml")));
        assertSuccessfulData(signUpResult, Map.of("signUp", Map.of("username", "bbakerman")));
    }

    @ParameterizedTest(name = "chained instrumentation={0}")
    @ValueSource(booleans = {false, true})
    public void aListCompletionExceptionSettlesTheRequestWithDataLoadersPresent(boolean chained) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("pets", environment -> Map.of(
                        "cats", List.of(Map.of("id", "cat-1")), "dogs", List.of(Map.of("id", "dog-1")))))
                .type("Cat", type -> type.dataFetcher("toys", environment -> new ThrowingOutputList()))
                .type("Dog", type -> type.dataFetcher("owner", environment ->
                        environment.<String, Map<String, String>>getDataLoader("owners").load("person")))
                .type("Owner", type -> type.dataFetcher("nation", environment ->
                        environment.<String, Map<String, String>>getDataLoader("nations").load("nation")))
                .build();
        Instrumentation single = SimplePerformantInstrumentation.INSTANCE;
        Instrumentation instrumentation = chained ? new ChainedInstrumentation(single, new ParseCountingInstrumentation()) : single;
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("a-list-completion-exception-settles-the-request-with-data-loaders-present-schema"), wiring).instrumentation(instrumentation).build();
        DataLoader<String, Map<String, String>> owners = DataLoaderFactory.newDataLoader(keys ->
                CompletableFuture.supplyAsync(() -> List.of(Map.of("id", "owner-1"))));
        DataLoader<String, Map<String, String>> nations = DataLoaderFactory.newDataLoader(keys ->
                CompletableFuture.supplyAsync(() -> List.of(Map.of("name", "nation-1"))));
        DataLoaderRegistry registry = new DataLoaderRegistry().register("owners", owners).register("nations", nations);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("a-list-completion-exception-settles-the-request-with-data-loaders-present-query")).dataLoaderRegistry(registry).build();

        Throwable failure = graphQL.executeAsync(input).handle((result, thrown) -> thrown)
                .orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(failure).hasRootCauseMessage("Simulated failure");
    }

    private static Stream<Arguments> beanPropertyCases() {
        return Stream.of(
                arguments("get String property / configured fetcher", "property", "String", false, "propertyValue"),
                arguments("get String property / singleton fetcher", "property", "String", true, "propertyValue"),
                arguments("is Boolean property / configured fetcher", "booleanField", "Boolean", false, true),
                arguments("is Boolean property / singleton fetcher", "booleanField", "Boolean", true, true),
                arguments("get Boolean property / configured fetcher", "booleanFieldWithGet", "Boolean", false, false),
                arguments("get Boolean property / singleton fetcher", "booleanFieldWithGet", "Boolean", true, false),
                arguments("public String field / configured fetcher", "publicField", "String", false, "publicValue"),
                arguments("public String field / singleton fetcher", "publicField", "String", true, "publicValue"));
    }

    private static Stream<Arguments> rootLocalContextCases() {
        return Stream.of(
                arguments("no local context", DOCUMENTS.text("root-local-context-cases-query"), null, singletonMap("context", null)),
                arguments("top-level field", DOCUMENTS.text("root-local-context-cases-query"), "test", Map.of("context", "test")),
                arguments("nested field", DOCUMENTS.text("root-local-context-cases-query-2"), "test", Map.of("nested", Map.of("context", "test"))));
    }

    private static Stream<Arguments> conditionalDirectiveCases() {
        String combined = DOCUMENTS.text("conditional-directive-cases-query");
        String skip = DOCUMENTS.text("conditional-directive-cases-query-2");
        String include = DOCUMENTS.text("conditional-directive-cases-query-3");
        return Stream.of(
                arguments("skip true and include true", combined, Map.of("skip", true, "include", true), false),
                arguments("skip true and include false", combined, Map.of("skip", true, "include", false), false),
                arguments("skip false and include true", combined, Map.of("skip", false, "include", true), true),
                arguments("skip false and include false", combined, Map.of("skip", false, "include", false), false),
                arguments("skip true", skip, Map.of("skip", true), false),
                arguments("skip false", skip, Map.of("skip", false), true),
                arguments("include true", include, Map.of("include", true), true),
                arguments("include false", include, Map.of("include", false), false));
    }

    private static RuntimeWiring rootField(String name, DataFetcher<?> fetcher) {
        return RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher(name, fetcher)).build();
    }

    private static DataFetcherResult<String> appendContext(DataFetchingEnvironment environment, boolean inherit) {
        Integer context = environment.getLocalContext();
        if (context == null) {
            context = environment.getGraphQlContext().get("key");
        }
        String source = environment.getSource();
        return DataFetcherResult.<String>newResult()
                .data(source + context + ",").localContext(inherit ? null : context + 1).build();
    }

    private static GraphQL listWithContexts() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Item", type -> type.dataFetcher("context", environment -> environment.getLocalContext())).build();
        return ContractSchema.graphQL(DOCUMENTS.text("list-with-contexts-schema"), wiring);
    }
}

package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.schema.AsyncDataFetcher;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactories;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class FetcherWiringContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/fetcher-wiring-documents.yaml");
    private static final String REGISTERED_FIELDS = DOCUMENTS.text("registered-fields");
    private static final Map<String, String> REGISTERED_DATA = Map.of(
            "codeRegistryField", "codeRegistryFieldValue",
            "nonCodeRegistryField", "nonCodeRegistryFieldValue",
            "neitherSpecified", "neitherSpecifiedValue");

    @ParameterizedTest(name = "custom executor={0}")
    @ValueSource(booleans = {false, true})
    public void asyncDataFetcherRunsOnItsExecutorAndCompletesTheField(boolean customExecutor) {
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> new Thread(task, "contract-fetcher"));
        AtomicReference<Thread> fetchThread = new AtomicReference<>();
        DataFetcher<String> wrapped = environment -> {
            fetchThread.set(Thread.currentThread());
            return "value";
        };
        DataFetcher<?> fetcher = customExecutor ? AsyncDataFetcher.async(wrapped, executor) : AsyncDataFetcher.async(wrapped);
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("async-data-fetcher-runs-on-its-executor-and-completes-the-field-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("field", fetcher)).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("async-data-fetcher-runs-on-its-executor-and-completes-the-field-query")).build();
        try {
            ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

            assertSuccessfulData(result, Map.of("field", "value"));
            assertThat(fetchThread.get()).isNotNull().isNotSameAs(Thread.currentThread());
            if (customExecutor) {
                assertThat(fetchThread.get().getName()).isEqualTo("contract-fetcher");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void wrappingFetchersMapsBothPlainAndFutureValuesWithTheFieldEnvironment() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("wrapping-fetchers-maps-both-plain-and-future-values-with-the-field-environment-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                        .dataFetcher("future", appendWorld(environment -> CompletableFuture.completedFuture("hello")))
                        .dataFetcher("plain", appendWorld(environment -> "goodbye"))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("wrapping-fetchers-maps-both-plain-and-future-values-with-the-field-environment-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("future", "hello world", "plain", "goodbye world"));
    }

    @Test
    public void dataFetcherFactoryRegistersItsFetcherForTheField() {
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(GraphQLFieldDefinition.newFieldDefinition().name("field").type(GraphQLString)
                        .dataFetcherFactory(DataFetcherFactories.useDataFetcher(environment -> "goodbye")))
                .build();
        GraphQL graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).build()).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("async-data-fetcher-runs-on-its-executor-and-completes-the-field-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", "goodbye"));
    }

    @Test
    public void seededCodeRegistrySuppliesTheDefaultFetcherForUnregisteredFields() {
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .defaultDataFetcher(DataFetcherFactories.useDataFetcher(environment ->
                        new StringBuilder(environment.getFieldDefinition().getName()).reverse().toString()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("seeded-code-registry-supplies-the-default-fetcher-for-unregistered-fields-schema"),
                RuntimeWiring.newRuntimeWiring().codeRegistry(registry).type("Query",
                        query -> query.dataFetcher("second", environment -> "registered")).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("seeded-code-registry-supplies-the-default-fetcher-for-unregistered-fields-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", "dleif", "second", "registered"));
    }

    @Test
    public void programmaticCodeRegistrySuppliesTheDefaultFetcherForUnregisteredFields() {
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(GraphQLFieldDefinition.newFieldDefinition().name("test").type(GraphQLString)).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .defaultDataFetcher(DataFetcherFactories.useDataFetcher(environment -> "hi")).build();
        GraphQL graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("programmatic-code-registry-supplies-the-default-fetcher-for-unregistered-fields-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("test", "hi"));
    }

    @ParameterizedTest(name = "SDL based={0}")
    @ValueSource(booleans = {false, true})
    public void registryAndFieldWiringCoexistWithPropertyFallback(boolean sdl) {
        GraphQLCodeRegistry.Builder registered = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(coordinates("Query", "codeRegistryField"),
                        (DataFetcher<String>) environment -> "codeRegistryFieldValue");
        GraphQL graphQL = sdl ? withSeededRegistry(registered) : withProgrammaticRegistry(registered.build());
        ExecutionInput input = ExecutionInput.newExecutionInput(REGISTERED_FIELDS)
                .root(Map.of("neitherSpecified", "neitherSpecifiedValue")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, REGISTERED_DATA);
        GraphQLObjectType queryType = graphQL.getGraphQLSchema().getQueryType();
        assertThat(graphQL.getGraphQLSchema().getCodeRegistry()
                .getDataFetcher(queryType, queryType.getFieldDefinition("neitherSpecified")))
                .isInstanceOf(SingletonPropertyDataFetcher.class);
    }

    @Test
    public void appliedDirectiveListArgumentsAcceptBothSingletonsAndLists() {
        DataFetcher<String> appliedValue = environment -> {
            GraphQLAppliedDirectiveArgument argument = environment.getFieldDefinition().getAppliedDirective("test")
                    .getArgument("value");
            return argument.<List<String>>getValue().get(0);
        };
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("applied-directive-list-arguments-accept-both-singletons-and-lists-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("testDefaultWorks", appliedValue)
                .dataFetcher("testItWorks", appliedValue).dataFetcher("testItIsNotBroken", appliedValue)).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("applied-directive-list-arguments-accept-both-singletons-and-lists-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("testDefaultWorks", "default", "testItWorks", "test", "testItIsNotBroken", "test"));
    }

    private static DataFetcher<?> appendWorld(DataFetcher<?> original) {
        return DataFetcherFactories.wrapDataFetcher(original, (DataFetchingEnvironment environment, Object value) ->
                value + " world");
    }

    private static GraphQL withSeededRegistry(GraphQLCodeRegistry.Builder registered) {
        return ContractSchema.graphQL(DOCUMENTS.text("with-seeded-registry-schema"), RuntimeWiring.newRuntimeWiring().codeRegistry(registered).type("Query",
                query -> query.dataFetcher("nonCodeRegistryField", environment -> "nonCodeRegistryFieldValue")).build());
    }

    private static GraphQL withProgrammaticRegistry(GraphQLCodeRegistry registered) {
        GraphQLObjectType queryType = GraphQLObjectType.newObject().name("Query")
                .field(GraphQLFieldDefinition.newFieldDefinition().name("codeRegistryField").type(GraphQLString))
                .field(GraphQLFieldDefinition.newFieldDefinition().name("nonCodeRegistryField").type(GraphQLString)
                        .dataFetcher(environment -> "nonCodeRegistryFieldValue"))
                .field(GraphQLFieldDefinition.newFieldDefinition().name("neitherSpecified").type(GraphQLString)).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(queryType).codeRegistry(registered).build()).build();
    }
}

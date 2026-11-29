package graphql.contract.execution;

import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class MutationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/mutation-documents.yaml");

    private static final String PLUS_SCHEMA = DOCUMENTS.text("plus-schema");
    private static final String PLUS_QUERY = DOCUMENTS.text("plus-query");
    private static final String COMPLEX_SCHEMA = DOCUMENTS.text("complex-schema");
    private static final String COMPLEX_OPERATION = DOCUMENTS.text("complex-operation");

    @ParameterizedTest(name = "with errors={0}")
    @ValueSource(booleans = {false, true})
    public void mutationsReturnEachIntermediateValueAndContinueAfterNullableErrors(boolean failDuringMutation) {
        AtomicInteger count = new AtomicInteger(6);
        List<Integer> writes = new ArrayList<>();
        DataFetcher<Map<String, Integer>> change = environment -> {
            AtomicInteger root = environment.getRoot();
            int value = environment.getArgument("newNumber");
            writes.add(value);
            root.set(value);
            return Map.of("theNumber", root.get());
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Mutation", mutation -> mutation
                .dataFetcher("changeTheNumber", change)
                .dataFetcher("failToChangeTheNumber", environment -> {
                    throw new IllegalStateException("change failed");
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("mutations-return-each-intermediate-value-and-continue-after-nullable-errors-schema"), wiring);
        String field = failDuringMutation ? "failToChangeTheNumber" : "changeTheNumber";
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("mutations-return-each-intermediate-value-and-continue-after-nullable-errors-query").formatted(field)).root(count).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> expected = new LinkedHashMap<>(Map.of(
                "first", Map.of("theNumber", 1), "second", Map.of("theNumber", 2), "fourth", Map.of("theNumber", 4)));
        expected.put("third", failDuringMutation ? null : Map.of("theNumber", 3));
        expected.put("fifth", failDuringMutation ? null : Map.of("theNumber", 5));
        assertThat(result.<Object>getData()).isEqualTo(expected);
        assertThat(count).hasValue(failDuringMutation ? 4 : 5);
        assertThat(writes).isEqualTo(failDuringMutation ? List.of(1, 2, 4) : List.of(1, 2, 3, 4, 5));
        if (failDuringMutation) {
            assertThat(result.getErrors()).hasOnlyElementsOfType(ExceptionWhileDataFetching.class)
                    .extracting(GraphQLError::getPath).containsExactly(List.of("third"), List.of("fifth"));
            return;
        }
        assertThat(result.getErrors()).isEmpty();
    }

    @Test
    public void asynchronousMutationFetchersReturnEachFieldResult() {
        GraphQL graphQL = plusMutations(environment -> CompletableFuture.supplyAsync(() -> argumentPlusSuffix(environment)));
        ExecutionInput input = ExecutionInput.newExecutionInput(PLUS_QUERY).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("plus1", 11, "plus2", 12, "plus3", 13));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"chaining", "exhausted", "default"})
    public void mutationDispatchesEachTopLevelDataLoaderInOrder(String mode) {
        List<List<Integer>> batches = new CopyOnWriteArrayList<>();
        DataLoader<Integer, Integer> loader = DataLoaderFactory.newDataLoader(keys -> {
            batches.add(List.copyOf(keys));
            return CompletableFuture.supplyAsync(() -> keys);
        });
        GraphQL graphQL = plusMutations(environment ->
                environment.<Integer, Integer>getDataLoader("top").load(argumentPlusSuffix(environment)));
        ExecutionInput input = request(PLUS_QUERY, mode, new DataLoaderRegistry().register("top", loader));

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertSuccessfulData(result, Map.of("plus1", 11, "plus2", 12, "plus3", 13));
        assertThat(batches).containsExactly(List.of(11), List.of(12), List.of(13));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedBatchCases")
    public void mutationsCombineSerialAndNestedBatches(String scenario, String mode, int repetitions) {
        DataFetcher<?> top = environment -> environment.<Integer, Integer>getDataLoader("top").load(argumentPlusSuffix(environment));
        DataFetcher<?> nested = environment -> environment.<String, Map<String, Object>>getDataLoader("nested")
                .load(environment.getField().getName(), environment.getExecutionStepInfo().getPath().getLevel());
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Mutation", mutation -> mutation.dataFetcher("topLevelF1", top).dataFetcher("topLevelF2", top)
                        .dataFetcher("topLevelF3", top).dataFetcher("topLevelF4", top))
                .type("ComplexType", type -> type.dataFetcher("f1", nested).dataFetcher("f3", nested)
                        .dataFetcher("f2", env -> Map.of()).dataFetcher("f4", env -> Map.of()))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(COMPLEX_SCHEMA, wiring);
        Map<String, Object> end = singletonMap("end", null);
        Map<String, Object> child = Map.of("f1", end, "f2", end, "f3", end, "f4", end);
        Map<String, Object> field = Map.of("f1", child, "f2", child, "f3", child, "f4", child);
        Map<String, Object> expected = Map.of("topLevelF1", field, "topLevelF2", field, "topLevelF3", field, "topLevelF4", field);

        for (int iteration = 0; iteration < repetitions; iteration++) {
            List<List<String>> nestedBatches = new CopyOnWriteArrayList<>();
            DataLoaderRegistry loaders = nestedLoaders(nestedBatches);
            ExecutionInput input = request(COMPLEX_OPERATION, mode, loaders);

            ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

            assertSuccessfulData(result, expected);
            assertThat(nestedBatches).singleElement().satisfies(keys -> assertThat(keys).containsExactlyInAnyOrder("f1", "f3"));
        }
    }

    private static Stream<Arguments> nestedBatchCases() {
        return Stream.of(
                arguments("chaining / once", "chaining", 1),
                arguments("exhausted / once", "exhausted", 1),
                arguments("default / once", "default", 1),
                arguments("chaining / repeated", "chaining", 150),
                arguments("exhausted / repeated", "exhausted", 150),
                arguments("default / repeated", "default", 150));
    }

    private static GraphQL plusMutations(DataFetcher<?> fetcher) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Mutation", mutation -> mutation
                .dataFetcher("plus1", fetcher).dataFetcher("plus2", fetcher).dataFetcher("plus3", fetcher)).build();
        return ContractSchema.graphQL(PLUS_SCHEMA, wiring);
    }

    private static int argumentPlusSuffix(DataFetchingEnvironment environment) {
        String field = environment.getField().getName();
        return environment.<Integer>getArgument("arg") + Character.digit(field.charAt(field.length() - 1), 10);
    }

    private static DataLoaderRegistry nestedLoaders(List<List<String>> nestedBatches) {
        DataLoader<Integer, Integer> top = DataLoaderFactory.newDataLoader(keys -> CompletableFuture.supplyAsync(() -> keys));
        DataLoader<String, Map<String, Object>> nested = DataLoaderFactory.newDataLoader((keys, context) -> {
            nestedBatches.add(List.copyOf(keys));
            return CompletableFuture.supplyAsync(() -> keys.stream().map(key -> Map.<String, Object>of()).toList());
        });
        return new DataLoaderRegistry().register("top", top).register("nested", nested);
    }

    private static ExecutionInput request(String query, String mode, DataLoaderRegistry registry) {
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(query).dataLoaderRegistry(registry);
        GraphQL.unusualConfiguration(input).dataloaderConfig()
                .enableDataLoaderChaining(mode.equals("chaining"))
                .enableDataLoaderExhaustedDispatching(mode.equals("exhausted"));
        return input.build();
    }
}

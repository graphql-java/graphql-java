package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.contract.helper.ContextOverridingFetchingEnvironment;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.language.Field;
import graphql.language.StringValue;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class FetchingEnvironmentContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/fetching-environment-documents.yaml");
    @Test
    public void operationArgumentsCannotBeMutatedByTheFetcher() {
        AtomicReference<UnsupportedOperationException> failure = new AtomicReference<>();
        GraphQL graphQL = echoGraphQL(environment -> {
            Map<String, Object> args = environment.getArguments();
            try {
                args.put("arg", "changed");
            } catch (UnsupportedOperationException exception) {
                failure.set(exception);
            }
            return args.get("arg");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-arguments-cannot-be-mutated-by-the-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "argVal"));
        assertThat(failure.get()).isNotNull();
    }

    @Test
    public void getArgumentOrDefaultDistinguishesPresentAndMissingArguments() {
        AtomicReference<DataFetchingEnvironment> observed = new AtomicReference<>();
        GraphQL graphQL = echoGraphQL(environment -> {
            observed.set(environment);
            return environment.getArgumentOrDefault("missing", "default");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-arguments-cannot-be-mutated-by-the-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "default"));
        assertThat(observed.get().<String>getArgument("missing")).isNull();
        assertThat(observed.get().<String>getArgument("arg")).isEqualTo("argVal");
        assertThat(observed.get().getArgumentOrDefault("arg", "default")).isEqualTo("argVal");
    }

    @Test
    public void deprecatedGetFieldsExposesMergedOperationFields() {
        AtomicReference<List<Field>> observed = new AtomicReference<>();
        GraphQL graphQL = echoGraphQL(environment -> {
            observed.set(environment.getFields());
            return environment.getArgument("arg");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("operation-arguments-cannot-be-mutated-by-the-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "argVal"));
        assertThat(observed.get()).singleElement().satisfies(field -> {
            assertThat(field.getName()).isEqualTo("echo");
            assertThat(field.getArguments()).singleElement().satisfies(argument -> {
                assertThat(argument.getName()).isEqualTo("arg");
                assertThat(argument.getValue()).isInstanceOfSatisfying(StringValue.class,
                        value -> assertThat(value.getValue()).isEqualTo("argVal"));
            });
        });
    }

    @Test
    public void delegatingEnvironmentKeepsRequestValuesWithAnOverriddenContext() {
        Map<String, Object> source = Map.of("source", true);
        Map<String, Object> root = Map.of("nested", source);
        AtomicReference<DataFetchingEnvironment> observed = new AtomicReference<>();
        GraphQLContext replacement = GraphQLContext.of(Map.of("key", "overriddenContext"));
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("delegating-environment-keeps-request-values-with-an-overridden-context-schema"),
                RuntimeWiring.newRuntimeWiring().type("Nested", type -> type.dataFetcher("echo", environment -> {
                    DataFetchingEnvironment delegated = new ContextOverridingFetchingEnvironment(environment, replacement);
                    observed.set(delegated);
                    return delegated.getArgumentOrDefault("arg", "fallback");
                })).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("delegating-environment-keeps-request-values-with-an-overridden-context-query"))
                .root(root).variables(Map.of("arg", "val1")).graphQLContext(Map.of("key", "context")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("nested", Map.of("echo", "val1")));
        DataFetchingEnvironment delegated = observed.get();
        assertThat(delegated.<Object>getSource()).isSameAs(source);
        assertThat(delegated.<Object>getRoot()).isSameAs(root);
        assertThat(delegated.<String>getContext()).isEqualTo("overriddenContext");
        assertThat(delegated.getGraphQlContext()).isSameAs(replacement);
        assertThat(delegated.getVariables()).isEqualTo(Map.of("arg", "val1"));
        assertThat(delegated.getArguments()).isEqualTo(Map.of("arg", "val1"));
        assertThat(delegated.getArgumentOrDefault("missing", "fallback")).isEqualTo("fallback");
    }

    private static GraphQL echoGraphQL(DataFetcher<?> fetcher) {
        return ContractSchema.graphQL(DOCUMENTS.text("echo-graph-ql-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("echo", fetcher)).build());
    }
}

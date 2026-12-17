package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.analysis.QueryTraverser;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.QueryTraversalTrace;
import graphql.contract.helper.ValidationCapture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class QueryTraversalContractTest {
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring()
            .wiringFactory(new ValidationFixtureWiring()).build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("traversalCases")
    public void visitsTheOperationWithItsSchemaTypesAndCoercedArguments(String label, int spockId,
                                                                         List<ContractFixture> visits) {
        for (ContractFixture visit : visits) {
            String sdl = visit.text("schema");
            GraphQLSchema schema = ContractSchema.graphQLBuilder(sdl, WIRING).build().getGraphQLSchema();
            Map<String, Object> variables = visit.values("variables");
            QueryTraversalTrace visitor = new QueryTraversalTrace(spockId == 858);
            AtomicReference<Object> accumulated = new AtomicReference<>();
            ValidationCapture capture = new ValidationCapture(document -> {
                QueryTraverser traverser = QueryTraverser.newQueryTraverser().schema(schema).document(document).variables(variables).build();
                accumulated.set(traverse(traverser, visitor, visit.text("method")));
                return document;
            });
            GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(capture).build();
            ExecutionInput input = ExecutionInput.newExecutionInput(visit.text("query")).variables(variables)
                    .graphQLContext(context -> context.put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger())).build();

            ExecutionResult result = graphQL.execute(input);

            assertThat(result).isNotNull();
            assertThat(capture.getDocument()).isNotNull();
            assertThat(visitor.getEvents()).containsExactlyElementsOf(visit.strings("events"));
            verifyAccumulatedValue(spockId, accumulated.get());
        }
    }

    private static void verifyAccumulatedValue(int spockId, Object accumulated) {
        if (spockId == 858) {
            assertThat(accumulated).isEqualTo("RESULT");
        }
    }

    private static Object traverse(QueryTraverser traverser, QueryTraversalTrace visitor, String method) {
        return switch (method) {
            case "visitPreOrder" -> {
                traverser.visitPreOrder(visitor);
                yield null;
            }
            case "visitPostOrder" -> {
                traverser.visitPostOrder(visitor);
                yield null;
            }
            case "visitDepthFirst" -> traverser.visitDepthFirst(visitor);
            default -> throw new IllegalArgumentException("Unknown traversal method " + method);
        };
    }

    private static Stream<Arguments> traversalCases() throws Exception {
        ContractFixture root = ContractFixture.read("/graphql/contract/execution/query-traversal.yaml");
        return root.rows("cases").map(row -> arguments("Spock " + row.text("id"),
                row.integer("id"), row.rows("visits").toList()));
    }
}

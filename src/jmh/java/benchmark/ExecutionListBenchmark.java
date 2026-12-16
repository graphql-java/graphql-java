package benchmark;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.GraphQLSchema;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static graphql.Assert.assertTrue;
import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLObjectType.newObject;

/**
 * Ported from graphql-java#4587 without its engine switches, so that the same fixture runs on every build.
 * That engine is selected with {@code -Dgraphql.execution.v2=true}.
 */
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 4, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionListBenchmark {
    private static final String QUERY = "{ rows { id name city state } }";

    @Param({"0", "1", "10", "100", "1000"})
    public int size;

    @Param({"false"})
    public boolean walk;

    private volatile int consumed;
    private GraphQL graphQL;
    private Map<String, Object> root;
    private PreparsedDocumentEntry document;

    @Setup
    public void setup() {
        var row = newObject().name("Row")
                .field(f -> f.name("id").type(GraphQLString))
                .field(f -> f.name("name").type(GraphQLString))
                .field(f -> f.name("city").type(GraphQLString))
                .field(f -> f.name("state").type(GraphQLString)).build();
        var query = newObject().name("Query").field(f -> f.name("rows").type(list(row))).build();
        Map<String, String> source = Map.of("id", "1", "name", "Grace", "city", "Brisbane", "state", "QLD");
        root = Map.of("rows", Collections.nCopies(size, source));
        graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).build())
                .preparsedDocumentProvider((input, parse) -> {
                    if (document == null) {
                        document = parse.apply(input);
                    }
                    return CompletableFuture.completedFuture(document);
                }).build();
        ExecutionResult result = execute();
        assertTrue(result.getErrors().isEmpty() && root.equals(result.getData()), "Unexpected response");
    }

    @Benchmark
    public ExecutionResult execute() {
        ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput(QUERY).root(root).build());
        if (walk) {
            consumed = consume(result);
        }
        return result;
    }

    private static int consume(ExecutionResult result) {
        Map<String, List<Map<String, Object>>> data = result.getData();
        int hash = 1;
        for (Map<String, Object> row : data.get("rows")) {
            for (var entry : row.entrySet()) {
                hash = 31 * hash + entry.hashCode();
            }
        }
        return hash;
    }
}

package benchmark;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.PlannedSelectionSet;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static graphql.Assert.assertTrue;

/** Complete pending resolvers in reverse order after the initial traversal. No executor or I/O in the timed path. */
@State(Scope.Thread)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionAsyncBenchmark {
    private static final int ROWS = 256;
    private static final String QUERY = "{ rows { value } }";

    @Param({"true", "false"})
    public boolean planned;

    @Param({"1", "256"})
    public int pending;

    private GraphQL graphQL;
    private PreparsedDocumentEntry document;

    @Setup
    public void setup() {
        var sdl = "type Query { rows: [Row!]! } type Row { value: Int! }";
        var wiring = RuntimeWiring.newRuntimeWiring().type("Row", type -> type.dataFetcher("value", env -> env.getSource()));
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring.build());
        graphQL = GraphQL.newGraphQL(schema).preparsedDocumentProvider((input, parse) -> {
            if (document == null) {
                document = parse.apply(input);
            }
            return CompletableFuture.completedFuture(document);
        }).build();
        var reference = execute(false);
        var candidate = execute(true);
        assertTrue(reference.getErrors().isEmpty() && candidate.getErrors().isEmpty()
                && reference.getData().equals(candidate.getData()), "Unexpected asynchronous response");
    }

    @Benchmark
    public ExecutionResult execute() {
        return execute(planned);
    }

    private ExecutionResult execute(boolean enabled) {
        List<CompletableFuture<Integer>> rows = new ArrayList<>(ROWS);
        for (int i = 0; i < ROWS; i++) {
            rows.add(i < pending ? new CompletableFuture<>() : CompletableFuture.completedFuture(i));
        }
        var input = ExecutionInput.newExecutionInput(QUERY).root(Map.of("rows", rows))
                .graphQLContext(context -> context.put(PlannedSelectionSet.ENABLED, enabled)).build();
        var result = graphQL.executeAsync(input);
        for (int i = pending - 1; i >= 0; i--) {
            rows.get(i).complete(i);
        }
        return result.join();
    }
}

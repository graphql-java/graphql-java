package benchmark;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.PlannedProjection;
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

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static graphql.Assert.assertTrue;

@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionSourcesBenchmark {
    private static final String SDL = """
            type Query { rows: [Row!]! numbers: [Int!]! }
            type Row { name: String! age: Int! active: Boolean! city: String! }
            """;

    @Param({"map", "bean", "record", "alternating", "mixed", "numbers"})
    public String source;

    @Param({"true", "false"})
    public boolean planned;

    @Param({"true"})
    public boolean compile;

    private GraphQL graphQL;
    private String query;
    private Map<String, Object> root;
    private PreparsedDocumentEntry document;

    @Setup
    public void setup() {
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), RuntimeWiring.newRuntimeWiring().build());
        graphQL = GraphQL.newGraphQL(schema).preparsedDocumentProvider((input, parse) -> {
            if (document == null) {
                document = parse.apply(input);
            }
            return CompletableFuture.completedFuture(document);
        }).build();
        query = switch (source) {
            case "numbers" -> "{ numbers }";
            case "mixed" -> "{ rows { label: name age active city } }";
            default -> "{ rows { label: name age } }";
        };
        root = Map.of("rows", IntStream.range(0, 512).mapToObj(this::row).toList(), "numbers", IntStream.range(0, 2048).boxed().toList());
        var reference = execute(false);
        var candidate = execute(true);
        assertTrue(reference.getErrors().isEmpty() && candidate.getErrors().isEmpty()
                && reference.getData().equals(candidate.getData()), "Unexpected source response");
    }

    private Object row(int i) {
        return switch (source) {
            case "record" -> new ExecutionRow("record", i);
            case "bean" -> new GetterAccessBenchmark.Pojo("bean", i);
            case "alternating" -> i % 2 == 0 ? new ExecutionRow("record", i) : new GetterAccessBenchmark.Pojo("bean", i);
            default -> Map.of("name", "map", "age", i, "active", i % 2 == 0, "city", "Brisbane");
        };
    }

    @Benchmark
    public ExecutionResult execute() {
        return execute(planned);
    }

    private ExecutionResult execute(boolean enabled) {
        return graphQL.execute(ExecutionInput.newExecutionInput(query).root(root)
                .graphQLContext(context -> context.put(PlannedSelectionSet.ENABLED, enabled).put(PlannedProjection.COMPILE, compile)));
    }
}

package benchmark;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.PlannedSelectionSet;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.TypeResolver;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.dataloader.BatchLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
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
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static graphql.Assert.assertTrue;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static java.util.stream.Collectors.joining;

/** Run with -t 1 -bm avgt for latency or -t 4 -bm thrpt for shared-engine throughput. */
@State(Scope.Benchmark)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 4, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionWorkloadBenchmark {
    private static final String SDL = """
            type Query { name: String!, row: Row!, rows: [Row!]!, nodes: [Node!]!, items: [Item!]! }
            type Row implements Node {
                id: Int!, name: String!, child: Row, custom: String!, future: String!, loaded: Int!
            }
            type Other implements Node { id: Int!, name: String! }
            interface Node { id: Int! }
            union Item = Row | Other
            """;
    private static final BatchLoader<Integer, Integer> BATCH = keys -> completedFuture(keys);

    @Param({"scalar", "wide", "deep", "list", "interface", "union", "custom", "future", "perLevel", "tracing"})
    public String workload;

    @Param({"false", "true"})
    public boolean planned;

    private String query;
    private GraphQL graphQL;
    private Map<String, Object> root;
    private PreparsedDocumentEntry document;

    @Setup
    public void setup() {
        query = queryForWorkload();
        var rows = IntStream.range(0, 256).mapToObj(i -> Map.of("id", i, "name", "Grace")).toList();
        Map<String, Object> row = Map.of("name", "Grace");
        for (int i = 0; i < 32; i++) {
            row = Map.of("child", row, "name", "Grace");
        }
        root = Map.of("name", "Grace", "row", row, "rows", rows, "nodes", rows, "items", rows);
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring());
        var builder = GraphQL.newGraphQL(schema).preparsedDocumentProvider((input, validate) -> {
            // Only setup populates the entry, before JMH publishes the benchmark state.
            if (document == null) {
                document = validate.apply(input);
            }
            return completedFuture(document);
        });
        if (workload.equals("tracing")) {
            builder.instrumentation(new TracingInstrumentation());
        }
        graphQL = builder.build();
        var reference = execute(false);
        var candidate = execute(true);
        assertTrue(reference.getErrors().isEmpty() && candidate.getErrors().isEmpty()
                && reference.getData().equals(candidate.getData()), "Inconsistent benchmark results");
    }

    private static RuntimeWiring wiring() {
        TypeResolver resolver = env -> {
            Map<String, Integer> value = env.getObject();
            return env.getSchema().getObjectType(value.get("id") % 2 == 0 ? "Row" : "Other");
        };
        return RuntimeWiring.newRuntimeWiring()
                .type("Node", type -> type.typeResolver(resolver))
                .type("Item", type -> type.typeResolver(resolver))
                .type("Row", type -> type
                        .dataFetcher("custom", env -> env.<Map<String, String>>getSource().get("name"))
                        .dataFetcher("future", env -> completedFuture(env.<Map<String, String>>getSource().get("name")))
                        .dataFetcher("loaded", env -> env.<Integer, Integer>getDataLoader("ids")
                                .load(env.<Map<String, Integer>>getSource().get("id"))))
                .build();
    }

    private String queryForWorkload() {
        return switch (workload) {
            case "scalar" -> "{ name }";
            case "wide" -> IntStream.range(0, 128).mapToObj(i -> "n" + i + ": name").collect(joining(" ", "{", "}"));
            case "deep" -> "{ row { " + "child { name ".repeat(32) + "}".repeat(32) + " } }";
            case "list", "tracing" -> "{ rows { id name } }";
            case "interface" -> "{ nodes { id ... on Row { name } } }";
            case "union" -> "{ items { ... on Row { id } ... on Other { name } } }";
            case "custom", "future" -> "{ rows { " + workload + " } }";
            case "perLevel" -> "{ rows { id loaded } }";
            default -> throw new IllegalArgumentException(workload);
        };
    }

    @Benchmark
    public ExecutionResult execute() {
        return execute(planned);
    }

    private ExecutionResult execute(boolean enabled) {
        var input = ExecutionInput.newExecutionInput(query).root(root)
                .graphQLContext(context -> context.put(PlannedSelectionSet.ENABLED, enabled));
        if (workload.equals("perLevel")) {
            input.dataLoaderRegistry(new DataLoaderRegistry().register("ids", DataLoaderFactory.newDataLoader(BATCH)));
        }
        return graphQL.execute(input.build());
    }
}

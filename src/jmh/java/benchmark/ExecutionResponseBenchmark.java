package benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.FlatResponseMapFactory;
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

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static graphql.Assert.assertTrue;

/** Independent, ordered source maps and rotating aliases. Include JSON in a separate measurement. */
@State(Scope.Thread)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionResponseBenchmark {
    private static final int ROWS = 512;
    private static final List<String> SCALARS = List.of("String", "Int", "String", "Boolean");
    private final ObjectMapper json = new ObjectMapper();

    @Param({"4", "8", "16"})
    public int width;

    @Param({"1", "16"})
    public int operations;

    @Param({"classic", "loop", "auto", "flat"})
    public String mode;

    private GraphQL graphQL;
    private String[] queries;
    private Map<String, Object> root;
    private int current;

    @Setup
    public void setup() throws JsonProcessingException {
        String fields = IntStream.range(0, width).mapToObj(i -> "f" + i + ": " + SCALARS.get(i % SCALARS.size()) + "!")
                .collect(Collectors.joining(" "));
        String sdl = "type Query { rows: [Row!]! } type Row { " + fields + " }";
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.newRuntimeWiring().build());
        Map<String, PreparsedDocumentEntry> documents = new HashMap<>();
        graphQL = GraphQL.newGraphQL(schema).preparsedDocumentProvider((input, parse) ->
                CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), ignored -> parse.apply(input)))).build();
        queries = new String[operations];
        root = Map.of("rows", IntStream.range(0, ROWS).mapToObj(this::row).toList());
        for (int i = 0; i < operations; i++) {
            queries[i] = query(i);
            byte[] expected = json.writeValueAsBytes(execute(i, "classic").toSpecification());
            ExecutionResult result = execute(i, mode);
            assertTrue(result.getErrors().isEmpty() && Arrays.equals(expected, json.writeValueAsBytes(result.toSpecification())),
                    "Response differs from the standard executor");
        }
    }

    private String query(int operation) {
        String fields = IntStream.range(0, width).mapToObj(i -> "r" + operation + "_" + i + ":f" + i)
                .collect(Collectors.joining(" "));
        return "{ rows { " + fields + " } }";
    }

    private Map<String, Object> row(int index) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < width; i++) {
            Object value = switch (SCALARS.get(i % SCALARS.size())) {
                case "Int" -> index + i;
                case "Boolean" -> index % 2 == 0;
                default -> "row " + index + " field " + i;
            };
            row.put("f" + i, value);
        }
        return row;
    }

    @Benchmark
    public ExecutionResult execute() {
        return execute((current++ & Integer.MAX_VALUE) % operations, mode);
    }

    @Benchmark
    public byte[] executeAndSerialize() throws JsonProcessingException {
        return json.writeValueAsBytes(execute().toSpecification());
    }

    private ExecutionResult execute(int index, String mode) {
        var builder = ExecutionInput.newExecutionInput(queries[index]).root(root)
                .graphQLContext(context -> context.put(PlannedSelectionSet.ENABLED, !mode.equals("classic"))
                        .put(PlannedProjection.COMPILE, mode.equals("auto")));
        if (mode.equals("flat")) {
            GraphQL.unusualConfiguration(builder).responseMapFactory().setFactory(FlatResponseMapFactory.INSTANCE);
        }
        return graphQL.execute(builder);
    }
}

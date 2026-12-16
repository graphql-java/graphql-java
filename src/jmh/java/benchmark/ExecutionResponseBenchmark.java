package benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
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
/**
 * Ported from graphql-java#4587 without its engine switches, so that the same fixture runs on every build.
 * That engine is selected with {@code -Dgraphql.execution.v2=true}.
 */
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

    private GraphQL graphQL;
    private String[] queries;
    private Map<String, Object> root;
    private int current;

    @Setup
    public void setup() {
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
            assertTrue(execute(i).getErrors().isEmpty(), "Unexpected response");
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
        return execute((current++ & Integer.MAX_VALUE) % operations);
    }

    @Benchmark
    public byte[] executeAndSerialize() throws JsonProcessingException {
        return json.writeValueAsBytes(execute().toSpecification());
    }

    private ExecutionResult execute(int index) {
        return graphQL.execute(ExecutionInput.newExecutionInput(queries[index]).root(root));
    }
}

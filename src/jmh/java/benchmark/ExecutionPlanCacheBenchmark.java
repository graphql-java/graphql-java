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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static graphql.Assert.assertTrue;

/** Compare reusable ASTs, an 80% hot query mix, conditional variables and ordinary text input. */
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
public class ExecutionPlanCacheBenchmark {
    private static final String SDL = "type Query { customer: Customer } type Customer { name: String age: Int }";
    private static final Map<String, Object> ROOT = Map.of("customer", Map.of("name", "Ada", "age", 39));

    @Param({"1", "32", "128", "1024"})
    public int operations;

    @Param({"plain", "skewed", "conditional", "uncached"})
    public String workload;

    @Param({"true", "false"})
    public boolean planned;

    private int current;
    private String[] queries;
    private GraphQL graphQL;

    @Setup
    public void setup() {
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), RuntimeWiring.newRuntimeWiring().build());
        var builder = GraphQL.newGraphQL(schema);
        if (!workload.equals("uncached")) {
            Map<String, PreparsedDocumentEntry> documents = new HashMap<>();
            builder.preparsedDocumentProvider((input, parse) ->
                    CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), ignored -> parse.apply(input))));
        }
        graphQL = builder.build();
        queries = new String[operations];
        for (int i = 0; i < operations; i++) {
            String selection = workload.equals("conditional")
                    ? "($show: Boolean!) { customer { name age @include(if: $show) } }"
                    : " { customer { name age } }";
            queries[i] = "query Lookup" + i + selection;
            var result = lookup(i, true);
            assertTrue(result.getErrors().isEmpty() && ROOT.equals(result.getData()), "Unexpected cached result");
        }
    }

    @Benchmark
    public ExecutionResult execute() {
        int turn = current++ & Integer.MAX_VALUE;
        int index = workload.equals("skewed") && turn % 5 != 0 ? 0 : turn % operations;
        return lookup(index, ((turn / operations) & 1) == 0);
    }

    private ExecutionResult lookup(int index, boolean showAge) {
        var input = ExecutionInput.newExecutionInput(queries[index])
                .root(ROOT)
                .graphQLContext(context -> context.put(PlannedSelectionSet.ENABLED, planned));
        if (workload.equals("conditional")) {
            input.variables(Map.of("show", showAge));
        }
        return graphQL.execute(input);
    }
}

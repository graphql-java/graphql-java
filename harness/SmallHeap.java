import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Executes many cached documents at random for 20 seconds, to be run with little more heap than the documents need.
 * Whatever a build keeps for a document has to pay for itself here.
 *
 * <pre>java -Xmx300m -cp some-jmh.jar harness/SmallHeap.java documents [combinations]</pre>
 */
public class SmallHeap {
    private static final String SDL = "type Query { item: Item } interface Thing { v: Int things: [Thing] }\n"
            + "type Item { id: ID! name: String items: [Item] item: Item value(x: Int): String things: [Thing] }\n"
            + "type One implements Thing { v: Int things: [Thing] one: String } type Two implements Thing { v: Int things: [Thing] }";

    public static void main(String[] args) {
        int documents = Integer.parseInt(args[0]);
        boolean combinations = args.length > 1;
        Object item = new Object();
        GraphQL graphQL = graphQL(item);
        String part = combinations
                ? "item { id @include(if: $a) name @include(if: $b) items { id value(x: 1) @skip(if: $c) item { id name @skip(if: $d) } } things { v things { v } ... on One { one } } } "
                : "item { id name items { id value(x: 1) item { id name } } things { v things { v } ... on One { one } } } ";
        String declarations = combinations ? "($a: Boolean!, $b: Boolean!, $c: Boolean!, $d: Boolean!)" : "";
        Random random = new Random(1);
        long end = System.nanoTime() + 20_000_000_000L;
        int requests = 0;
        while (System.nanoTime() < end) {
            String query = "query Q" + random.nextInt(documents) + declarations + " { " + part.repeat(6) + "}";
            ExecutionInput.Builder input = ExecutionInput.newExecutionInput(query);
            if (combinations) {
                input.variables(Map.of("a", random.nextBoolean(), "b", random.nextBoolean(), "c", random.nextBoolean(), "d", random.nextBoolean()));
            }
            ExecutionResult result = graphQL.execute(input.build());
            if (!result.getErrors().isEmpty()) {
                throw new IllegalStateException(result.getErrors().toString());
            }
            requests++;
        }
        long collecting = ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(collector -> collector.getCollectionTime()).sum();
        System.out.println(requests + " requests, " + collecting + " ms garbage collection");
        System.exit(0);
    }

    private static GraphQL graphQL(Object item) {
        Map<String, PreparsedDocumentEntry> cache = new ConcurrentHashMap<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("item", environment -> item))
                .type("Item", type -> type.dataFetcher("id", environment -> "1").dataFetcher("name", environment -> "n").dataFetcher("items", environment -> List.of(item, item))
                        .dataFetcher("item", environment -> item).dataFetcher("value", environment -> "x").dataFetcher("things", environment -> List.of("One", "Two", "One")))
                .type("One", type -> type.dataFetcher("v", environment -> 1).dataFetcher("one", environment -> "1").dataFetcher("things", environment -> List.of("Two", "One")))
                .type("Two", type -> type.dataFetcher("v", environment -> 2).dataFetcher("things", environment -> List.of("One", "Two")))
                .type("Thing", type -> type.typeResolver(environment -> environment.getSchema().getObjectType(environment.getObject())))
                .build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring))
                .preparsedDocumentProvider((input, parse) -> CompletableFuture.completedFuture(cache.computeIfAbsent(input.getQuery(), text -> parse.apply(input))))
                .build();
    }
}

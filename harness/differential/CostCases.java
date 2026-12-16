import com.sun.management.ThreadMXBean;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The {@code cost} mode of {@link Driver}: how much is allocated for requests in which something that the engine keeps, by document or by
 * request, is large while what is executed is small, or is used from very many places.  Also for documents that are cached but used with one schema after
 * another, and for those that are rejected only after much of them was read.
 */
class CostCases {
    private static final String SDL = "type Query { item: Item items: [Item] made: [Made] things: [Thing] value(x: Int): String }\n"
            + "type Mutation { item(x: Int): Item items: [Item] }\n type Subscription { items: Item }\n"
            + "type Item { value(x: Int): String self: Item items: [Item] numbers: [Int] }\n union Made = Item\n"
            + "interface Thing { value(x: Int): String }\n"
            + repeat(40, i -> "type T" + i + " implements Thing { value(x: Int): String }\n");
    private static final int OBJECTS = 20_000;
    private static final String WIDE = repeat(1_000, i -> "a" + i + ": value(x: $v) ");

    private static final String[][] CASES = {
            {"many argument fields, then a mutation returning a list", "mutation($v: Int) { item(x: $v) { " + WIDE + "} items { last: value(x: $v) } }"},
            {"many mutations, then one returning a list", "mutation($v: Int) { " + repeat(400, i -> "m" + i + ": item(x: $v) { value(x: $v) } ") + "items { last: value(x: $v) } }"},
            {"many argument fields that are left out, then a list", "query($v: Int, $no: Boolean = false) { item @include(if: $no) { " + WIDE + "} items { last: value(x: $v) } }"},
            {"many argument fields on a type that is not there, for each event", "subscription($v: Int) { items { value(x: $v) items { self { " + WIDE + "} } } }"},
            {"many argument fields", "query($v: Int) { " + WIDE + "}"},
            {"a type that is made up for each object", "query($v: Int) { made { ... on Item { value(x: $v) } } }"},
            {"many types with many fields", "query($v: Int) { things { " + repeat(40, i -> "... on T" + i + " { " + repeat(20, j -> "f" + j + ": value(x: $v) ") + "} ") + "} }"},
            {"lists of numbers", "{ items { numbers } }"},
    };

    /** One small operation of a document that also has a large one. */
    private static final String UNUSED = "query A { item { self { items { numbers } } } } query B($v: Int) { " + WIDE + "}";
    private static final String[][] SCHEMAS_IN_TURN = {
            {"a document used with two schemas in turn", "2"},
            {"a document used with twenty schemas in turn", "20"},
            {"a document used with a new schema each time", "24"},
    };
    private static final String TOO_MANY = "a ".repeat(15_100) + "}";
    private static final String[][] REJECTED = {
            {"too many tokens", "{ " + TOO_MANY},
            {"too many tokens after a block string of empty lines", "{ s(b: \"\"\"" + "\n".repeat(800_000) + "\"\"\") " + TOO_MANY},
            {"too many tokens after a block string of short lines", "{ s(b: \"\"\"" + "  x\n".repeat(200_000) + "\"\"\") " + TOO_MANY},
            {"too many tokens after a string of escapes", "{ s(b: \"" + "\\n".repeat(400_000) + "\") " + TOO_MANY},
            {"too many numbers", "{ s(b: [" + "1234567890.1234567890e10 ".repeat(15_100) + "]) }"},
            {"too many comments", "{ " + "a #c\n".repeat(15_100) + "}"},
            {"too much whitespace", "{ a" + " ".repeat(300_000) + "}"},
            {"a block string of short lines, and a brace too many", "{ s(b: \"\"\"" + "  x\n".repeat(200_000) + "\"\"\") } }"},
    };

    static String run(int round) {
        int index = round;
        if (index < CASES.length) {
            return CASES[index][0] + "\n" + bytes(CASES[index][1], null, 1, false);
        }
        index -= CASES.length;
        if (index < SCHEMAS_IN_TURN.length) {
            return SCHEMAS_IN_TURN[index][0] + "\n" + bytes(UNUSED, "A", Integer.parseInt(SCHEMAS_IN_TURN[index][1]), false);
        }
        index -= SCHEMAS_IN_TURN.length;
        return index < REJECTED.length ? REJECTED[index][0] + "\n" + bytes(REJECTED[index][1], null, 1, true) : "end";
    }

    private static long bytes(String query, String operationName, int schemas, boolean rejected) {
        Map<String, PreparsedDocumentEntry> documents = new ConcurrentHashMap<>();
        List<GraphQL> instances = IntStream.range(0, schemas).mapToObj(i -> {
            GraphQL.Builder builder = GraphQL.newGraphQL(schema());
            if (!rejected) {
                builder.preparsedDocumentProvider((input, compute) -> CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), text -> compute.apply(input))));
            }
            return builder.build();
        }).toList();
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        // the last ones, when compiled code no longer allocates what it can avoid
        long before = 0;
        for (int i = 0; i < 24; i++) {
            if (i == 20) {
                before = threads.getCurrentThreadAllocatedBytes();
            }
            ExecutionResult result = instances.get(i % schemas).execute(ExecutionInput.newExecutionInput(query).operationName(operationName).variables(Map.of("v", 1)).build());
            if (result.getErrors().isEmpty() == rejected) {
                throw new IllegalStateException(result.getErrors().toString());
            }
            if (result.getData() instanceof Publisher) {
                consume(result.getData());
            }
        }
        return (threads.getCurrentThreadAllocatedBytes() - before) / 4;
    }

    private static GraphQLSchema schema() {
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring();
        IntStream.range(0, 40).forEach(i -> wiring.type("T" + i, type -> type.dataFetcher("value", environment -> "v")));
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring
                .type("Query", type -> type.defaultDataFetcher(environment -> value(environment.getFieldDefinition().getName())))
                .type("Mutation", type -> type.defaultDataFetcher(environment -> value(environment.getFieldDefinition().getName())))
                .type("Subscription", type -> type.dataFetcher("items", environment -> events()))
                .type("Item", type -> type.dataFetcher("value", environment -> "v").dataFetcher("self", environment -> "self")
                        .dataFetcher("items", environment -> Collections.emptyList()).dataFetcher("numbers", environment -> Collections.nCopies(20, 1)))
                .type("Thing", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("T" + environment.<Integer>getObject() % 40)))
                .type("Made", type -> type.typeResolver(environment -> GraphQLObjectType.newObject(environment.getSchema().getObjectType("Item")).build()))
                .build());
    }

    private static Object value(String field) {
        return switch (field) {
            case "items" -> Collections.nCopies(OBJECTS, "item");
            case "made" -> Collections.nCopies(OBJECTS / 10, "made");
            case "things" -> IntStream.range(0, OBJECTS / 10).boxed().toList();
            default -> field;
        };
    }

    private static Publisher<Object> events() {
        return subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean started;

            @Override
            public void request(long count) {
                if (!started) {
                    started = true;
                    for (int i = 0; i < OBJECTS / 10; i++) {
                        subscriber.onNext("event");
                    }
                    subscriber.onComplete();
                }
            }

            @Override
            public void cancel() {
            }
        });
    }

    private static void consume(Publisher<Object> publisher) {
        publisher.subscribe(new Subscriber<>() {
            @Override
            public void onSubscribe(Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(Object item) {
            }

            @Override
            public void onError(Throwable failure) {
                throw new IllegalStateException(failure);
            }

            @Override
            public void onComplete() {
            }
        });
    }

    private static String repeat(int count, IntFunction<String> text) {
        return IntStream.range(0, count).mapToObj(text).collect(Collectors.joining());
    }
}

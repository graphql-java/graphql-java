import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.TypeResolutionEnvironment;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.LightDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The {@code memory} mode of {@link Driver}: what stays in memory after a request.
 * <p>
 * First, how much of a request can still be reached from something that a data fetcher or type resolver was given and has kept.  Then what the library keeps
 * for documents that are cached.
 */
class MemoryCases {
    private static final String SDL = "type Query { items: [Thing] item: Item }\n interface Thing { name: String }\n"
            + "type Item implements Thing { name: String self: Thing items: [Item] lazy: String }";
    private static final int CACHED = 3_000;
    private static final long ALLOWED = 20L << 20;

    private static final Map<String, Function<DataFetchingEnvironment, Object>> KEPT = Map.of(
            "environment", environment -> environment,
            "used environment", environment -> {
                environment.getArguments();
                environment.getExecutionStepInfo().getParent();
                environment.getSelectionSet().getFields();
                return environment;
            },
            "step info", DataFetchingEnvironment::getExecutionStepInfo,
            "path", environment -> environment.getExecutionStepInfo().getPath());
    private static final List<String> PATHS = List.of("/items", "/items[1]/name", "/items[1]/self/items", "/items[1]/self/items[0]/items[1]/name", "/item/self/name");

    /** One request, which keeps one thing, and everything that was made for it. */
    private static class Case {
        final List<WeakReference<Object>> made = new ArrayList<>();
        final List<Runnable> pending = new ArrayList<>();
        final boolean asynchronous;
        final Function<DataFetchingEnvironment, Object> fromFetcher;
        final String path;
        Object kept;

        Case(boolean asynchronous, String path, Function<DataFetchingEnvironment, Object> fromFetcher) {
            this.asynchronous = asynchronous;
            this.path = path;
            this.fromFetcher = fromFetcher;
        }

        <T> T track(T value) {
            made.add(new WeakReference<>(value));
            return value;
        }

        Object fetch(DataFetchingEnvironment environment) {
            if (fromFetcher != null && environment.getExecutionStepInfo().getPath().toString().equals(path)) {
                kept = fromFetcher.apply(environment);
            }
            Object value = switch (environment.getFieldDefinition().getName()) {
                case "items" -> track(new ArrayList<>(List.of(track(new Object()), track(new Object()))));
                case "name" -> track(new String("name"));
                default -> track(new Object());
            };
            if (!asynchronous) {
                return value;
            }
            CompletableFuture<Object> future = new CompletableFuture<>();
            pending.add(() -> future.complete(value));
            return future;
        }

        void trackResult(Object value) {
            if (value instanceof Map) {
                track(value);
                ((Map<?, ?>) value).values().forEach(this::trackResult);
            } else if (value instanceof List && !((List<?>) value).isEmpty()) {
                track(value);
                ((List<?>) value).forEach(this::trackResult);
            }
        }
    }

    static String run(int round) {
        List<String> names = new ArrayList<>(List.of("lazy supplier", "type resolution environment"));
        KEPT.keySet().stream().sorted().forEach(kept -> PATHS.forEach(path -> names.add(kept + " " + path)));
        if (round < names.size() * 2) {
            boolean asynchronous = round % 2 == 1;
            String name = names.get(round / 2);
            return (asynchronous ? "objects reachable from an asynchronous " : "objects reachable from a ") + name + "\n" + reachable(name, asynchronous);
        }
        return switch (round - names.size() * 2) {
            case 0 -> "cached documents, in units of 20 MB\n" + cachedDocuments(false);
            case 1 -> "cached documents with all combinations of variables, in units of 20 MB\n" + cachedDocuments(true);
            case 2 -> "cached documents with many operations and fragments, in units of 20 MB\n" + largeDocuments(true);
            case 3 -> "cached documents with many fields that have many arguments, in units of 20 MB\n" + largeDocuments(false);
            case 4 -> "tasks of finished threads reachable from a context\n" + tasksReachable(environment -> environment.getGraphQlContext());
            case 5 -> "tasks of finished threads reachable from an environment\n" + tasksReachable(environment -> environment);
            default -> "end";
        };
    }

    /** The task of a thread is usually the whole handling of a request.  The second half of the requests here never completes. */
    private static long tasksReachable(Function<DataFetchingEnvironment, Object> toKeep) {
        List<Object> kept = new ArrayList<>();
        List<WeakReference<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            boolean completes = i < 10;
            GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), RuntimeWiring.newRuntimeWiring()
                    .type("Query", type -> type.dataFetcher("item", environment -> {
                        kept.add(toKeep.apply(environment));
                        return completes ? null : new CompletableFuture<>();
                    })).type("Thing", type -> type.typeResolver(environment -> null)).build())).build();
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    graphQL.executeAsync(ExecutionInput.newExecutionInput("{ item { name } }").build());
                }
            };
            tasks.add(new WeakReference<>(task));
            Thread thread = i % 2 == 0 ? Thread.ofPlatform().start(task) : Thread.ofVirtual().start(task);
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        used();
        long reachable = tasks.stream().filter(task -> task.get() != null).count();
        if (kept.size() != tasks.size()) {
            throw new IllegalStateException("only here so that they are kept until now");
        }
        return reachable;
    }

    private static long reachable(String name, boolean asynchronous) {
        String[] parts = name.split(" (?=/)");
        Case run = new Case(asynchronous, parts.length == 2 ? parts[1] : "", parts.length == 2 ? KEPT.get(parts[0]) : null);
        request(run, name);
        if (run.kept == null) {
            throw new IllegalStateException("nothing was kept");
        }
        long before = -1;
        for (int i = 0; i < 20; i++) {
            System.gc();
            long now = run.made.stream().filter(value -> value.get() != null).count();
            if (now == before) {
                break;
            }
            before = now;
        }
        if (run.kept == null) {
            throw new IllegalStateException("only here so that it is kept until now");
        }
        return before;
    }

    private static void request(Case run, String name) {
        DataFetcher<Object> fetcher = run::fetch;
        LightDataFetcher<Object> lazy = new LightDataFetcher<>() {
            @Override
            public Object get(GraphQLFieldDefinition field, Object source, Supplier<DataFetchingEnvironment> environment) {
                if (name.equals("lazy supplier")) {
                    run.kept = environment;
                }
                return run.track(new String("lazy"));
            }

            @Override
            public Object get(DataFetchingEnvironment environment) {
                throw new IllegalStateException("not for light data fetchers");
            }
        };
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.defaultDataFetcher(fetcher))
                .type("Item", type -> type.defaultDataFetcher(fetcher).dataFetcher("lazy", lazy))
                .type("Thing", type -> type.typeResolver(environment -> resolve(run, name, environment)))
                .build())).build();
        CompletableFuture<ExecutionResult> future = graphQL.executeAsync(ExecutionInput.newExecutionInput(
                "{ items { ...I } item { ...I } } fragment I on Item { name lazy self { name ... on Item { lazy items { name items { name lazy } } } } }").build());
        for (int i = 0; i < run.pending.size(); i++) {
            run.pending.get(i).run();
        }
        run.pending.clear();
        ExecutionResult result = future.join();
        if (!result.getErrors().isEmpty()) {
            throw new IllegalStateException(result.getErrors().toString());
        }
        run.trackResult(result.getData());
    }

    private static graphql.schema.GraphQLObjectType resolve(Case run, String name, TypeResolutionEnvironment environment) {
        if (name.equals("type resolution environment")) {
            run.kept = environment;
        }
        return environment.getSchema().getObjectType("Item");
    }

    /** What several more executions add to the documents after their first one. */
    private static long cachedDocuments(boolean combinations) {
        Map<String, PreparsedDocumentEntry> documents = new ConcurrentHashMap<>();
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), RuntimeWiring.newRuntimeWiring()
                        .type("Query", type -> type.dataFetcher("items", environment -> List.of("item", "item")).dataFetcher("item", environment -> "item"))
                        .type("Item", type -> type.dataFetcher("name", environment -> "name").dataFetcher("self", environment -> "self").dataFetcher("items", environment -> List.of("item")))
                        .type("Thing", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Item"))).build()))
                .preparsedDocumentProvider((input, compute) -> CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), text -> compute.apply(input)))).build();
        execute(graphQL, 0);
        long before = used();
        for (int bits = 0; bits < (combinations ? 16 : 3); bits++) {
            execute(graphQL, combinations ? bits : 0);
        }
        long added = used() - before;
        if (documents.size() != CACHED || graphQL.getGraphQLSchema() == null) {
            throw new IllegalStateException("only here so that they are kept until now");
        }
        return Math.max(1, (added + ALLOWED - 1) / ALLOWED);
    }

    /** What is added by executing each operation of a few large documents, or each document some more times. */
    private static long largeDocuments(boolean operations) {
        Map<String, PreparsedDocumentEntry> documents = new ConcurrentHashMap<>();
        String arguments = IntStream.range(0, 40).mapToObj(i -> "a" + i + ": Int" + (i % 2 == 0 ? "" : " = " + i)).collect(Collectors.joining(" "));
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { a: String s(" + arguments + "): String }"),
                        RuntimeWiring.newRuntimeWiring().type("Query", type -> type.defaultDataFetcher(environment -> "value")).build()))
                .preparsedDocumentProvider((input, compute) -> CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), text -> compute.apply(input)))).build();
        List<String> queries = IntStream.range(0, 20).mapToObj(document -> "# " + document + "\n" + (operations
                ? IntStream.range(0, 1_100).mapToObj(i -> "query q" + i + " { ...f" + i + " } fragment f" + i + " on Query { a }").collect(Collectors.joining("\n"))
                : "{ " + IntStream.range(0, 400).mapToObj(i -> "s" + i + ": s").collect(Collectors.joining(" ")) + " }")).toList();
        queries.forEach(query -> execute(graphQL, query, operations ? "q0" : null));
        long before = used();
        for (int i = 0; i < (operations ? 1_100 : 3); i++) {
            for (String query : queries) {
                execute(graphQL, query, operations ? "q" + i : null);
            }
        }
        long added = used() - before;
        if (documents.size() != queries.size() || graphQL.getGraphQLSchema() == null) {
            throw new IllegalStateException("only here so that they are kept until now");
        }
        return Math.max(1, (added + ALLOWED - 1) / ALLOWED);
    }

    private static void execute(GraphQL graphQL, String query, String operationName) {
        ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput(query).operationName(operationName).build());
        if (!result.getErrors().isEmpty()) {
            throw new IllegalStateException(result.getErrors().toString());
        }
    }

    private static void execute(GraphQL graphQL, int bits) {
        Map<String, Object> variables = Map.of("a", (bits & 1) != 0, "b", (bits & 2) != 0, "c", (bits & 4) != 0, "d", (bits & 8) != 0);
        for (int i = 0; i < CACHED; i++) {
            String query = "query Q" + i + "($a: Boolean!, $b: Boolean!, $c: Boolean!, $d: Boolean!) { items { ...I } item { name @skip(if: $a) ...I } }\n"
                    + "fragment I on Item { name @skip(if: $b) self { name ... on Item { items { name @skip(if: $c) items { name @skip(if: $d) self { name } } } } } }";
            ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput(query).variables(variables).build());
            if (!result.getErrors().isEmpty()) {
                throw new IllegalStateException(result.getErrors().toString());
            }
        }
    }

    private static long used() {
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            System.gc();
            least = Math.min(least, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        }
        return least;
    }
}

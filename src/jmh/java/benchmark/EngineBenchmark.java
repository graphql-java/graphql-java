package benchmark;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static java.util.stream.Collectors.toList;
import static java.util.stream.IntStream.range;

/**
 * Exercises the execution engine through {@link GraphQL#executeAsync(ExecutionInput)} using realistic response shapes.
 * <p>
 * Parsing and validation are cached unless the query name ends in "Uncached", so the numbers isolate execution.
 * Asynchronous fetchers are completed by the benchmark thread itself, which keeps the runs deterministic.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(2)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class EngineBenchmark {

    private static final String SDL = ""
            + "type Query { products(first: Int = 1000): [Product!]! search: [SearchResult] viewer: User asyncProducts: [AsyncProduct] }\n"
            + "interface Node { id: ID! }\n"
            + "union SearchResult = Product | User\n"
            + "enum Status { ACTIVE RETIRED }\n"
            + "type Price { amount: Float! currency: String! }\n"
            + "type User implements Node { id: ID! name: String email: String }\n"
            + "type Product implements Node { id: ID! name: String! sku: String inStock: Boolean! count: Int! status: Status!\n"
            + "   price(currency: String = \"USD\", rounded: Boolean): Price! seller: User tags: [String!]! }\n"
            + "type AsyncProduct { id: ID! name: String price: AsyncPrice seller: User }\n"
            + "type AsyncPrice { amount: Float! currency: String! }\n";

    private static final Map<String, String> QUERIES = Map.of(
            "tiny", "{ viewer { id name } }",
            "tinyUncached", "{ viewer { id name } }",
            "typicalUncached", "query Q($currency: String!, $withSeller: Boolean!) { viewer { ...U } products(first: 5) { id name status "
                    + "price(currency: $currency) { amount currency } seller @include(if: $withSeller) { ...U } } } fragment U on User { id name email }",
            "scalars", "{ products { id name sku inStock count status } }",
            "nested", "{ products { id name price { amount currency } seller { id name email } tags } }",
            "arguments", "query Q($currency: String!) { products { id price(currency: $currency, rounded: true) { amount } } }",
            "abstract", "{ search { __typename ... on Node { id } ... on Product { name sku } ... on User { userName: name email } } }",
            "async", "{ asyncProducts { id name price { amount currency } seller { id name } } }"
    );

    @Param({"tiny", "tinyUncached", "typicalUncached", "scalars", "nested", "arguments", "abstract", "async"})
    public String query;

    @Param({"none", "chained", "observing", "observingAll"})
    public String instrumentation;

    private GraphQL graphQL;
    private String queryText;
    private Map<String, Object> variables;

    @Setup(Level.Trial)
    public void setup() {
        queryText = QUERIES.get(query);
        variables = queryText.contains("$currency") ? Map.of("currency", "EUR", "withSeller", true) : Map.of();

        GraphQL.Builder builder = GraphQL.newGraphQL(buildSchema());
        if (!query.endsWith("Uncached")) {
            builder.preparsedDocumentProvider(cachingProvider());
        }
        if (instrumentation.equals("chained")) {
            builder.instrumentation(new ChainedInstrumentation(List.of(new SimplePerformantInstrumentation(), new SimplePerformantInstrumentation())));
        }
        if (instrumentation.equals("observing")) {
            builder.instrumentation(new FieldTimer());
        }
        if (instrumentation.equals("observingAll")) {
            builder.instrumentation(new StepCounter());
        }
        graphQL = builder.build();

        ExecutionResult result = execute(new Pending());
        if (!result.getErrors().isEmpty() || result.getData() == null) {
            throw new IllegalStateException("Benchmark query must succeed: " + result.getErrors());
        }
    }

    @Benchmark
    public ExecutionResult execute(Pending pending) {
        CompletableFuture<ExecutionResult> future = graphQL.executeAsync(
                ExecutionInput.newExecutionInput().query(queryText).variables(variables).root(pending).build());
        Runnable next;
        while ((next = pending.tasks.poll()) != null) {
            next.run();
        }
        return future.join();
    }

    private GraphQLSchema buildSchema() {
        List<Product> products = range(0, 1000).mapToObj(Product::new).collect(toList());
        List<Object> searchResults = new ArrayList<>();
        for (Product product : products) {
            searchResults.add(product);
            searchResults.add(product.getSeller());
        }
        List<Product> asyncProducts = products.subList(0, 100);
        DataFetcher<?> later = environment -> later(environment.<Pending>getRoot(), environment.<Product>getSource(), environment.getField().getName());

        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type
                        .dataFetcher("products", environment -> products.subList(0, environment.<Integer>getArgument("first")))
                        .dataFetcher("search", environment -> searchResults)
                        .dataFetcher("viewer", environment -> products.get(0).getSeller())
                        .dataFetcher("asyncProducts", environment -> asyncProducts))
                .type("AsyncProduct", type -> type.dataFetcher("price", later).dataFetcher("seller", later))
                .type("SearchResult", type -> type.typeResolver(environment -> resolve(environment.getSchema(), environment.getObject())))
                .type("Node", type -> type.typeResolver(environment -> resolve(environment.getSchema(), environment.getObject())))
                .build();
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
    }

    private static CompletableFuture<Object> later(Pending pending, Product product, String fieldName) {
        CompletableFuture<Object> future = new CompletableFuture<>();
        Object value = fieldName.equals("price") ? product.getPrice() : product.getSeller();
        pending.tasks.add(() -> future.complete(value));
        return future;
    }

    private static GraphQLObjectType resolve(GraphQLSchema schema, Object object) {
        return schema.getObjectType(object instanceof Product ? "Product" : "User");
    }

    private static PreparsedDocumentProvider cachingProvider() {
        Map<String, PreparsedDocumentEntry> cache = new ConcurrentHashMap<>();
        return (executionInput, compute) -> {
            PreparsedDocumentEntry entry = cache.get(executionInput.getQuery());
            if (entry == null) {
                entry = compute.apply(executionInput);
                cache.put(executionInput.getQuery(), entry);
            }
            return CompletableFuture.completedFuture(entry);
        };
    }

    /** Each thread completes the futures of its own requests. They share everything else, as in a server. */
    @State(Scope.Thread)
    public static class Pending {
        private final Deque<Runnable> tasks = new ArrayDeque<>();
    }

    /** What a tracing or metrics instrumentation does for each field. */
    private static class FieldTimer extends SimplePerformantInstrumentation {
        private volatile long lastDuration;

        @Override
        public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            if (parameters.isTrivialDataFetcher()) {
                return FieldFetchingInstrumentationContext.NOOP;
            }
            String name = parameters.getEnvironment().getExecutionStepInfo().getResultKey();
            return new FieldFetchingInstrumentationContext() {
                @Override
                public void onDispatched() {
                }

                @Override
                public void onCompleted(Object result, Throwable failure) {
                    lastDuration = name.length();
                }
            };
        }
    }

    /** Follows every step of the execution. */
    private static class StepCounter extends FieldTimer {
        private volatile int lastSize;

        @Override
        public InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            String name = parameters.getField().getName();
            return SimpleInstrumentationContext.whenCompleted((result, failure) -> lastSize = name.length());
        }

        @Override
        public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            String name = parameters.getField().getName();
            return SimpleInstrumentationContext.whenCompleted((result, failure) -> lastSize = name.length());
        }

        @Override
        public ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            lastSize = parameters.getExecutionStrategyParameters().getFields().size();
            return ExecuteObjectInstrumentationContext.NOOP;
        }
    }

    public static class Price {
        private final double amount;

        Price(double amount) {
            this.amount = amount;
        }

        public double getAmount() {
            return amount;
        }

        public String getCurrency() {
            return "USD";
        }
    }

    public static class User {
        private final String id;

        User(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return "user";
        }

        public String getEmail() {
            return "user@example.com";
        }
    }

    public static class Product {
        private final int index;
        private final String id;
        private final User seller;
        private final Price price;

        Product(int index) {
            this.index = index;
            this.id = "product-" + index;
            this.seller = new User("user-" + index);
            this.price = new Price(index + 0.5);
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return "product";
        }

        public String getSku() {
            return id;
        }

        public boolean isInStock() {
            return true;
        }

        public int getCount() {
            return index;
        }

        public String getStatus() {
            return "ACTIVE";
        }

        public Price getPrice() {
            return price;
        }

        public User getSeller() {
            return seller;
        }

        public List<String> getTags() {
            return List.of("new", "sale", "featured");
        }
    }
}

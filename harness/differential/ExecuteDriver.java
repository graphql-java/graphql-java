import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphQLUnusualConfiguration.CancellationConfig;
import graphql.GraphqlErrorBuilder;
import graphql.ParseAndValidate;
import graphql.TrivialDataFetcher;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.DataFetcherExceptionHandler;
import graphql.execution.DataFetcherExceptionHandlerParameters;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.DataFetcherResult;
import graphql.execution.DefaultValueUnboxer;
import graphql.execution.EngineRunningObserver;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStepInfo;
import graphql.execution.ExecutionStrategy;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.FieldValueInfo;
import graphql.execution.MergedField;
import graphql.execution.NonNullableFieldValidator;
import graphql.execution.ResponseMapFactory;
import graphql.execution.ResultNodesInfo;
import graphql.execution.ResultPath;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.conditional.ConditionalNodeDecision;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.dataloader.DataLoaderDispatchingContextKeys;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.EnumValue;
import graphql.language.Field;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.execution.values.InputInterceptor;
import graphql.extensions.ExtensionsBuilder;
import graphql.language.IntValue;
import graphql.schema.Coercing;
import graphql.schema.CoercingSerializeException;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactory;
import graphql.schema.DataFetcherFactoryEnvironment;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedOutputType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.schema.GraphQLUnionType;
import graphql.schema.LightDataFetcher;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.SchemaTransformer;
import graphql.schema.TypeResolver;
import graphql.schema.idl.FieldWiringEnvironment;
import graphql.schema.idl.InterfaceWiringEnvironment;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.ScalarWiringEnvironment;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.UnionWiringEnvironment;
import graphql.schema.idl.WiringFactory;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The {@code execute} and {@code executeStress} modes of {@link Driver}: random operations against real schemas, with
 * fetchers whose behaviour is a pure function of the source object and the field, so that both builds see the same world.
 * <p>
 * {@code execute} is single threaded.  Futures are completed by the driving thread in a seeded order and the order of every
 * callback into user code is part of the outcome.  {@code executeStress} completes them from a pool and compares the results
 * without their order.
 */
class ExecuteDriver {

    private static final String[] SCHEMAS = {
            "directive @defer(if: Boolean! = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT\n"
                    + "type Query { node(id: ID = \"q\" any: Any kind: Kind): Node nodes: [Node] must: User! users(first: Int = 3, filter: Filter): [User!]! matrix: [[Int]] users2: [[User!]!] pets: [Pet]! any: Any me: User query: Query secret: String }\n"
                    + "type Mutation { one(a: Int): User two: User! three: [Pet!] four: Int }\n"
                    + "type Subscription { events: User names: String! list: [Pet] }\n"
                    + "input Filter { name: String! = \"n\" kinds: [Kind!] nested: Filter flag: Boolean }\n"
                    + "input One @oneOf { a: Int b: Any c: [Int] }\n enum Kind { CAT DOG FISH }\n scalar Any\n"
                    + "interface Node { id: ID! }\n union Pet = Cat | Dog | User\n"
                    + "type User implements Node { id: ID! name: String friends(n: Int! = 2): [User] best(any: Any = \"d\"): User strict: User! pet(one: One, any: [Any!] = [1]): Pet kind: Kind kinds: [Kind!]! any: Any anyMust: Any! score: Float must: String! }\n"
                    + "type Cat implements Node { id: ID! name: String! owner: User lives: Int! any: [Any!] }\n"
                    + "type Dog implements Node { id: ID! name: String owner: User! tags: [String!]! kind: Kind! }",
            "type Query { a: A! as: [A!]! deep: [[[A]!]!] leaf: String u: U count: Int }\n"
                    + "type A { a: A! b: B as: [A!] name(upper: Boolean, x: [Int!]): String n: Int! }\n"
                    + "type B { a: A bs: [B] name: String! id: ID! u: U! }\n union U = A | B\n"
                    + "type Mutation { a: A! b: B c(i: Int!): Int! }",
            "type Query { products: [Product!]! search: [Result] viewer: User }\n"
                    + "interface Named { name: String }\n interface Entity implements Named { name: String id: ID! }\n"
                    + "union Result = Product | User\n"
                    + "type Product implements Named & Entity { name: String id: ID! price(currency: String = \"USD\"): Price! seller: User tags: [String] related: [Product] }\n"
                    + "type Price { amount: Float! currency: String! }\n"
                    + "type User implements Named & Entity { name: String id: ID! email: String products: [Product] manager: Entity }"
    };

    private static final ThreadLocal<Object[]> LAST_SCHEMA = new ThreadLocal<>();
    private static final ThreadLocal<Case> CURRENT = new ThreadLocal<>();
    private static final GraphQLSchema[] OWN = Arrays.stream(SCHEMAS).map(sdl -> schema(sdl, 1)).toArray(GraphQLSchema[]::new);
    private static final GraphQLSchema[] OWN_OTHER = Arrays.stream(SCHEMAS).map(ExecuteDriver::otherSchema).toArray(GraphQLSchema[]::new);
    // every field is read from its source object, the way it is without any wiring
    private static final GraphQLSchema[] OWN_PLAIN = Arrays.stream(SCHEMAS).map(sdl -> schema(sdl, Wiring.ONLY_PROPERTIES)).toArray(GraphQLSchema[]::new);
    // defaults that only become values when a field is fetched, which an InputInterceptor can change
    private static final GraphQLSchema[] OWN_EXTERNAL = Arrays.stream(OWN).map(ExecuteDriver::withExternalDefaults).toArray(GraphQLSchema[]::new);
    private static final String[] VARIANTS = {"none", "chained", "logging", "subclass", "fetching", "cached", "tracing", "delegating"};
    private static final Pattern IDENTITY = Pattern.compile("Lambda/0x[0-9a-f]+(@[0-9a-f]+)?|(?<=dataFetcherFactory=)[\\w.$]+@[0-9a-f]+|@[0-9a-f]{1,8}\\b");
    // a future as a value of a scalar; how many others depend on it is nobody's business
    private static final Pattern FUTURE = Pattern.compile("java\\.util\\.concurrent\\.CompletableFuture@[0-9a-f]+\\[[^\\]]*\\]");
    private static final Pattern TIMES = Pattern.compile("(startTime|endTime|startOffset|duration): (Long )?[^,]*");
    private static final ExecutorService POOL = Executors.newFixedThreadPool(8, runnable -> {
        Thread thread = new Thread(runnable, "stress");
        thread.setDaemon(true);
        return thread;
    });

    // for whole requests, which wait for the pool
    private static final ExecutorService REQUESTS = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "request");
        thread.setDaemon(true);
        return thread;
    });

    static String run(String text, int round, long documentSeed, boolean stress) {
        long seed = mix(documentSeed, round + (stress ? 7 : 0));
        GraphQLSchema[] schemas = round % 2 == 0 ? corpusSchemas(text) : null;
        if (schemas == null) {
            int own = (int) Math.floorMod(seed, (long) OWN.length);
            GraphQLSchema[] first = switch (pick(seed, 130, 6)) {
                case 0, 1 -> OWN_PLAIN;
                case 2 -> OWN_EXTERNAL;
                default -> OWN;
            };
            schemas = new GraphQLSchema[]{first[own], OWN_OTHER[own]};
        }
        GraphQLSchema schema = schemas[0];
        Operation operation = new Operation(schema, new Random(seed), stress);
        StringBuilder out = new StringBuilder();
        String kind = null;
        for (String variant : VARIANTS) {
            Case run = new Case(schemas, operation, seed, variant, stress);
            CURRENT.set(run);
            // the publisher for deferred results hands failures to the thread
            Thread.currentThread().setUncaughtExceptionHandler((thread, failure) -> run.log("uncaught " + describe(failure)));
            String outcome;
            try {
                outcome = run.run();
            } catch (Throwable e) {
                run.kind = "DRIVER FAILED";
                outcome = describe(e) + Arrays.toString(Arrays.copyOf(e.getStackTrace(), 6));
            }
            CURRENT.remove();
            if (kind == null || run.kind.equals("DRIVER FAILED")) {
                kind = run.kind;
            }
            out.append("=== ").append(variant).append('\n').append(outcome);
        }
        return kind + " (" + operation.text + "\nvariables " + operation.variables + ")\n" + IDENTITY.matcher(FUTURE.matcher(out).replaceAll("a future")).replaceAll("@");
    }

    private static GraphQLSchema[] corpusSchemas(String text) {
        Object[] last = LAST_SCHEMA.get();
        if (last == null || !last[0].equals(text)) {
            GraphQLSchema[] schemas = null;
            if (text.contains("type ") && text.length() < 60_000) {
                try {
                    schemas = new GraphQLSchema[]{schema(text, 1), null};
                    schemas[1] = otherSchema(text);
                } catch (Exception | StackOverflowError e) {
                    // no schema at all, or no other one
                }
            }
            LAST_SCHEMA.set(last = new Object[]{text, schemas});
        }
        return (GraphQLSchema[]) last[1];
    }

    private static GraphQLSchema schema(String sdl, int salt) {
        TypeDefinitionRegistry registry = new SchemaParser().parse(sdl);
        return new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.newRuntimeWiring().wiringFactory(new Wiring(salt)).build());
    }

    /** Accepts the same operations, but with other data fetchers and other nullability. */
    private static GraphQLSchema otherSchema(String sdl) {
        return schema(sdl.replace("ID!", "ID").replace("String!", "String"), 2);
    }

    private static GraphQLSchema withExternalDefaults(GraphQLSchema schema) {
        return SchemaTransformer.transformSchema(schema, new GraphQLTypeVisitorStub() {
            @Override
            public TraversalControl visitGraphQLArgument(GraphQLArgument node, TraverserContext<GraphQLSchemaElement> context) {
                if (!(node.getArgumentDefaultValue().getValue() instanceof IntValue)) {
                    return TraversalControl.CONTINUE;
                }
                int value = ((IntValue) node.getArgumentDefaultValue().getValue()).getValue().intValue();
                return changeNode(context, node.transform(builder -> builder.defaultValueProgrammatic(value)));
            }
        });
    }

    static long mix(long a, long b) {
        long z = a * 0x9E3779B97F4A7C15L + b + 0x632BE59BD9B4E019L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static long mix(long a, String b) {
        long h = a;
        for (int i = 0; i < b.length(); i++) {
            h = h * 1_000_003 + b.charAt(i);
        }
        return mix(h, b.length());
    }

    static int pick(long hash, int salt, int bound) {
        return (int) Math.floorMod(mix(hash, salt), (long) bound);
    }

    // ------------------------------------------------------------------------------------------------ the operation

    /** One random operation with its variables. */
    static class Operation {
        final GraphQLSchema schema;
        final Random random;
        final Map<String, Object> variables = new LinkedHashMap<>();
        final Map<String, String> declarations = new LinkedHashMap<>();
        final Map<String, String> argumentsPerKey = new HashMap<>();
        final List<String> fragments = new ArrayList<>();
        final Map<String, String> fragmentsByType = new LinkedHashMap<>();
        // at most one: the order in which several fragments of one object are started is that of a HashSet of identities
        boolean defer;
        final boolean incremental;
        final boolean broken;
        final String type;
        final String text;
        int budget;

        Operation(GraphQLSchema schema, Random random, boolean stress) {
            this.schema = schema;
            this.random = random;
            this.incremental = !stress && random.nextInt(12) == 0;
            this.defer = incremental;
            this.broken = random.nextInt(60) == 0 && !stress;
            this.budget = 5 + random.nextInt(35);
            int roll = random.nextInt(20);
            GraphQLObjectType root = schema.getQueryType();
            String operationType = "query";
            if (roll < 5 && schema.getMutationType() != null) {
                root = schema.getMutationType();
                operationType = "mutation";
            } else if (roll < 7 && schema.getSubscriptionType() != null) {
                root = schema.getSubscriptionType();
                operationType = "subscription";
            }
            this.type = operationType;
            String selection = operationType.equals("subscription") ? "{ " + field(root, 4) + " }" : selection(root, 5);
            if (!operationType.equals("subscription") && random.nextInt(25) == 0) {
                // nothing at all is selected, as long as the variable is not flipped
                declarations.put("never", "Boolean!");
                variables.put("never", false);
                selection = "{ ... @include(if: $never) " + selection + "} ";
            }
            StringBuilder builder = new StringBuilder(operationType).append(" Op");
            if (!declarations.isEmpty()) {
                builder.append('(');
                declarations.forEach((name, declaration) -> builder.append('$').append(name).append(": ").append(declaration).append(' '));
                builder.append(')');
            }
            builder.append(' ').append(selection);
            fragments.forEach(fragment -> builder.append('\n').append(fragment));
            this.text = builder.toString();
        }

        private String selection(GraphQLCompositeType type, int depth) {
            StringBuilder out = new StringBuilder("{ ");
            int count = 1 + random.nextInt(5);
            for (int i = 0; i < count; i++) {
                int roll = random.nextInt(20);
                if (roll < 3 && depth > 0) {
                    out.append(inlineFragment(type, depth));
                } else if (roll < 5 && depth > 0) {
                    out.append(fragmentSpread(type, depth));
                } else if (roll == 5 || !(type instanceof GraphQLFieldsContainer)) {
                    if (type instanceof GraphQLUnionType && depth > 0 && roll > 8) {
                        out.append(inlineFragment(type, depth));
                    } else {
                        out.append(random.nextInt(4) == 0 ? "t: __typename" : "__typename").append(directives(false)).append(' ');
                    }
                } else {
                    out.append(field((GraphQLFieldsContainer) type, depth));
                }
            }
            if (broken && random.nextInt(8) == 0) {
                out.append("doesNotExist ");
            }
            return out.append("} ").toString();
        }

        private String field(GraphQLFieldsContainer type, int depth) {
            if (type == schema.getQueryType() && random.nextInt(40) == 0) {
                return random.nextBoolean() ? "__schema { queryType { name fields { name type { kind name } } } } " : "__type(name: \"" + type.getName() + "\") { name kind } ";
            }
            List<GraphQLFieldDefinition> fields = type.getFieldDefinitions();
            GraphQLFieldDefinition field = fields.get(random.nextInt(fields.size()));
            GraphQLType unwrapped = GraphQLTypeUtil.unwrapAll(field.getType());
            for (int i = 0; i < 6 && unwrapped instanceof GraphQLCompositeType && (depth <= 0 || budget <= 0); i++) {
                field = fields.get(random.nextInt(fields.size()));
                unwrapped = GraphQLTypeUtil.unwrapAll(field.getType());
            }
            if (unwrapped instanceof GraphQLCompositeType && (depth <= -2 || budget <= -5)) {
                return "__typename ";
            }
            budget--;
            String alias = random.nextInt(6) == 0 ? field.getName() + random.nextInt(2) + ": " : "";
            if (random.nextInt(80) == 0) {
                alias = "clash: ";
            }
            String out = alias + field.getName() + arguments(type, field, alias) + directives(false) + " ";
            return unwrapped instanceof GraphQLCompositeType ? out + selection((GraphQLCompositeType) unwrapped, depth - 1) : out;
        }

        private String arguments(GraphQLFieldsContainer type, GraphQLFieldDefinition field, String alias) {
            if (field.getArguments().isEmpty()) {
                return "";
            }
            return argumentsPerKey.computeIfAbsent(field.getName() + alias, key -> {
                StringBuilder out = new StringBuilder();
                for (GraphQLArgument argument : field.getArguments()) {
                    boolean required = argument.getType() instanceof GraphQLNonNull && !argument.hasSetDefaultValue();
                    if (!required && random.nextInt(3) == 0) {
                        continue;
                    }
                    if (required && random.nextInt(60) == 0) {
                        continue;
                    }
                    out.append(argument.getName()).append(": ");
                    if (random.nextInt(4) == 0) {
                        String name = "v" + declarations.size();
                        declarations.put(name, GraphQLTypeUtil.simplePrint(argument.getType()));
                        if (random.nextInt(8) != 0) {
                            variables.put(name, input(argument.getType(), 3, false));
                        }
                        out.append('$').append(name);
                    } else {
                        out.append(input(argument.getType(), 3, true));
                    }
                    out.append(' ');
                }
                return out.length() == 0 ? "" : "(" + out + ")";
            });
        }

        private Object input(GraphQLType type, int depth, boolean literal) {
            if (type instanceof GraphQLNonNull) {
                return input(GraphQLTypeUtil.unwrapOne(type), depth, literal);
            }
            if (type instanceof GraphQLList) {
                List<Object> items = new ArrayList<>();
                for (int i = random.nextInt(3); i > 0; i--) {
                    items.add(input(GraphQLTypeUtil.unwrapOne(type), depth, literal));
                }
                return literal ? items.toString() : items;
            }
            if (type instanceof GraphQLEnumType) {
                List<String> names = ((GraphQLEnumType) type).getValues().stream().map(value -> value.getName()).toList();
                return names.get(random.nextInt(names.size()));
            }
            if (type instanceof GraphQLInputObjectType) {
                Map<String, Object> fields = new LinkedHashMap<>();
                for (GraphQLInputObjectField field : ((GraphQLInputObjectType) type).getFieldDefinitions()) {
                    boolean required = field.getType() instanceof GraphQLNonNull && !field.hasSetDefaultValue();
                    if (required || (depth > 0 && random.nextBoolean())) {
                        fields.put(field.getName(), depth < -4 ? (literal ? "null" : null) : input(field.getType(), depth - 1, literal));
                    }
                }
                if (!literal) {
                    return fields;
                }
                StringBuilder out = new StringBuilder("{");
                fields.forEach((name, value) -> out.append(name).append(": ").append(value).append(' '));
                return out.append('}').toString();
            }
            int number = random.nextInt(5);
            String name = ((GraphQLScalarType) type).getName();
            if (name.equals("Int") || name.equals("Float")) {
                return literal ? Integer.toString(number) : (Object) number;
            }
            if (name.equals("Boolean")) {
                return literal ? Boolean.toString(number > 2) : (Object) (number > 2);
            }
            return literal ? "\"s" + number + "\"" : "s" + number;
        }

        private String directives(boolean fragment) {
            StringBuilder out = new StringBuilder();
            if (random.nextInt(9) == 0) {
                out.append(" @").append(random.nextBoolean() ? "skip" : "include").append("(if: ");
                if (random.nextBoolean()) {
                    out.append(random.nextBoolean());
                } else {
                    String name = "b" + random.nextInt(3);
                    if (declarations.put(name, "Boolean!") == null) {
                        variables.put(name, random.nextBoolean());
                    }
                    out.append('$').append(name);
                }
                out.append(')');
            }
            if (fragment && defer && random.nextInt(2) == 0) {
                defer = false;
                out.append(" @defer").append(random.nextBoolean() ? "" : "(label: \"l" + random.nextInt(3) + "\")");
            }
            return out.toString();
        }

        private GraphQLCompositeType condition(GraphQLCompositeType type) {
            List<GraphQLCompositeType> candidates = new ArrayList<>(List.of(type));
            if (type instanceof GraphQLInterfaceType) {
                candidates.addAll(schema.getImplementations((GraphQLInterfaceType) type));
            } else if (type instanceof GraphQLUnionType) {
                for (GraphQLNamedOutputType member : ((GraphQLUnionType) type).getTypes()) {
                    candidates.add((GraphQLCompositeType) member);
                    ((GraphQLObjectType) member).getInterfaces().forEach(parent -> candidates.add((GraphQLCompositeType) parent));
                }
            } else {
                ((GraphQLObjectType) type).getInterfaces().forEach(parent -> candidates.add((GraphQLCompositeType) parent));
            }
            return candidates.get(random.nextInt(candidates.size()));
        }

        private String inlineFragment(GraphQLCompositeType type, int depth) {
            GraphQLCompositeType condition = random.nextInt(4) == 0 ? type : condition(type);
            String on = condition == type && random.nextBoolean() ? "" : " on " + condition.getName();
            return "..." + on + directives(true) + " " + selection(condition, depth - 1);
        }

        private String fragmentSpread(GraphQLCompositeType type, int depth) {
            GraphQLCompositeType condition = condition(type);
            String name = random.nextInt(3) == 0 ? fragmentsByType.get(condition.getName()) : null;
            if (name == null) {
                String body = selection(condition, depth - 1);
                name = "F" + fragments.size();
                fragments.add("fragment " + name + " on " + condition.getName() + directives(false) + " " + body);
                fragmentsByType.put(condition.getName(), name);
            }
            return "..." + name + directives(true) + " ";
        }
    }

    // ------------------------------------------------------------------------------------------------ the schema wiring

    static class Wiring implements WiringFactory {
        static final int ONLY_PROPERTIES = -1;
        private final int salt;

        Wiring(int salt) {
            this.salt = salt;
        }

        @Override
        public boolean providesScalar(ScalarWiringEnvironment environment) {
            return !List.of("Int", "Float", "String", "Boolean", "ID").contains(environment.getScalarTypeDefinition().getName());
        }

        @Override
        public GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
            String name = environment.getScalarTypeDefinition().getName();
            return GraphQLScalarType.newScalar().name(name).definition(environment.getScalarTypeDefinition()).coercing(new RandomCoercing(name)).build();
        }

        @Override
        public boolean providesTypeResolver(InterfaceWiringEnvironment environment) {
            return true;
        }

        @Override
        public TypeResolver getTypeResolver(InterfaceWiringEnvironment environment) {
            return resolver(environment.getInterfaceTypeDefinition().getName());
        }

        @Override
        public boolean providesTypeResolver(UnionWiringEnvironment environment) {
            return true;
        }

        @Override
        public TypeResolver getTypeResolver(UnionWiringEnvironment environment) {
            return resolver(environment.getUnionTypeDefinition().getName());
        }

        @Override
        public boolean providesDataFetcherFactory(FieldWiringEnvironment environment) {
            return kind(environment) > 3;
        }

        private int kind(FieldWiringEnvironment environment) {
            // the subscription root and introspection need real fetchers
            if (environment.getParentType().getName().equals("Subscription")) {
                return 10;
            }
            if (salt == ONLY_PROPERTIES) {
                return 0;
            }
            return pick(mix(salt, environment.getParentType().getName() + "." + environment.getFieldDefinition().getName()), 1, 14);
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> DataFetcherFactory<T> getDataFetcherFactory(FieldWiringEnvironment environment) {
            String name = environment.getFieldDefinition().getName();
            DataFetcher<?> fetcher = switch (kind(environment)) {
                case 4 -> PropertyDataFetcher.fetching(name);
                case 5 -> new Light(false);
                case 6 -> new Light(true);
                case 7 -> (TrivialDataFetcher<Object>) ExecuteDriver::fetch;
                default -> ExecuteDriver::fetch;
            };
            if (kind(environment) == 8) {
                return new CountingFactory<>((DataFetcher<T>) fetcher, true);
            }
            if (kind(environment) == 9) {
                return new CountingFactory<>((DataFetcher<T>) fetcher, false);
            }
            return (DataFetcherFactory<T>) graphql.schema.DataFetcherFactories.useDataFetcher(fetcher);
        }
    }

    /** A factory that is not constant: asked again for every fetch. */
    static class CountingFactory<T> implements DataFetcherFactory<T> {
        private final DataFetcher<T> fetcher;
        private final boolean viaField;

        CountingFactory(DataFetcher<T> fetcher, boolean viaField) {
            this.fetcher = fetcher;
            this.viaField = viaField;
        }

        @Override
        public DataFetcher<T> get(DataFetcherFactoryEnvironment environment) {
            log("factory(env) " + environment.getFieldDefinition().getName());
            return environment2 -> fetcher.get(environment2);
        }

        @Override
        public DataFetcher<T> get(GraphQLFieldDefinition field) {
            log("factory " + field.getName());
            return viaField ? environment -> fetcher.get(environment) : null;
        }

        private static void log(String line) {
            Case run = CURRENT.get();
            if (run != null) {
                run.log(line);
            }
        }
    }

    static class Light implements LightDataFetcher<Object> {
        private final boolean usesEnvironment;

        Light(boolean usesEnvironment) {
            this.usesEnvironment = usesEnvironment;
        }

        @Override
        public Object get(GraphQLFieldDefinition field, Object source, Supplier<DataFetchingEnvironment> environment) throws Exception {
            if (usesEnvironment) {
                if (environment.get() != environment.get()) {
                    throw new IllegalStateException("environment is not memoized");
                }
                return fetch(environment.get());
            }
            if (!(source instanceof Source)) {
                return null;
            }
            Source object = (Source) source;
            object.run.log("light " + object + "." + field.getName());
            object.run.mayKeep(mix(object.hash, field.getName()), environment);
            return object.run.fetched(mix(object.hash, field.getName()), field.getType(), null);
        }

        @Override
        public Object get(DataFetchingEnvironment environment) throws Exception {
            return fetch(environment);
        }
    }

    static TypeResolver resolver(String abstractType) {
        return environment -> {
            Object source = environment.getObject();
            Case run = environment.getGraphQLContext().get("case");
            Source object = source instanceof Source ? (Source) source : null;
            StringBuilder line = new StringBuilder("resolve ").append(abstractType).append(' ').append(show(source))
                    .append(" field=").append(environment.getField().getName()).append(" type=").append(GraphQLTypeUtil.simplePrint(environment.getFieldType()))
                    .append(" lc=").append((Object) environment.getLocalContext()).append(" args=").append(environment.getArguments());
            if (object != null && pick(object.hash, 51, 12) == 0) {
                line.append(" selected=").append(selected(() -> environment.getSelectionSet().getFields().stream().map(field -> field.getQualifiedName()).toList()));
            }
            run.log(line.toString());
            if (object == null) {
                return null;
            }
            int roll = run.calm ? 1000 : pick(object.hash, 50, 200);
            if (roll < 3) {
                return null;
            }
            if (roll < 6) {
                return environment.getSchema().getQueryType();
            }
            if (roll < 7 && !run.stress) {
                throw new IllegalStateException("resolver failed for " + object);
            }
            return object.type;
        };
    }

    static String selected(Supplier<Object> supplier) {
        try {
            return String.valueOf(supplier.get());
        } catch (Throwable e) {
            return e.getClass().getSimpleName();
        }
    }

    static Object fetch(DataFetchingEnvironment environment) throws Exception {
        Case run = environment.getGraphQlContext().get("case");
        Object source = environment.getSource();
        long place = mix(source instanceof Source ? ((Source) source).hash : 5, environment.getFieldDefinition().getName());
        // the arguments are settled by now
        run.mayIntercept(place);
        run.mayKeep(place, () -> environment);
        ExecutionStepInfo info = environment.getExecutionStepInfo();
        long hash = mix(source instanceof Source ? ((Source) source).hash : 5, environment.getFieldDefinition().getName());
        hash = environment.getArguments().isEmpty() ? hash : mix(hash, environment.getArguments().toString());
        StringBuilder line = new StringBuilder("fetch ").append(info.getPath()).append(' ').append(show(source)).append(" args=").append(environment.getArguments())
                .append(" lc=").append((Object) environment.getLocalContext());
        if (pick(hash, 60, 6) == 0) {
            line.append(" parent=").append(GraphQLTypeUtil.simplePrint(environment.getParentType())).append(" type=").append(GraphQLTypeUtil.simplePrint(environment.getFieldType()))
                    .append(" fields=").append(environment.getMergedField().getFields().size()).append(" variables=").append(environment.getVariables().keySet())
                    .append(" directives=").append(environment.getQueryDirectives().getImmediateDirectivesByName().keySet())
                    .append(" root=").append(show(environment.getRoot()));
            describe(info, line);
        }
        if (pick(hash, 61, 25) == 0) {
            line.append(" selected=").append(selected(() -> environment.getSelectionSet().getFields().stream().map(field -> field.getQualifiedName()).toList()));
        }
        run.log(line.toString());
        if (!run.stress && pick(hash, 64, 6) == 0) {
            environment.getArguments().values().forEach(value -> changeInput(run, value));
        }
        if (run.stress && pick(hash, 63, 8) == 0) {
            Thread.yield();
        }
        if (environment.getParentType() == environment.getGraphQLSchema().getSubscriptionType() && environment.getParentType() != null) {
            return run.events(hash, environment.getFieldType());
        }
        return run.fetched(hash, environment.getFieldType(), environment);
    }

    /** A data fetcher may change the lists and input objects it is given, and others must see that or not as before. */
    @SuppressWarnings("unchecked")
    private static void changeInput(Case run, Object value) {
        try {
            if (value instanceof List) {
                ((List<Object>) value).add("changed");
                run.log("changed list");
            } else if (value instanceof Map) {
                ((Map<String, Object>) value).put("changed", true);
                run.log("changed object");
            }
        } catch (UnsupportedOperationException e) {
            run.log("cannot change " + value);
        }
    }

    static void describe(ExecutionStepInfo info, StringBuilder out) {
        for (ExecutionStepInfo step = info; step != null; step = step.getParent()) {
            out.append(" <").append(step.getPath()).append(' ').append(step.simplePrint()).append(' ')
                    .append(step.getObjectType() == null ? null : step.getObjectType().getName()).append(' ')
                    .append(step.getField() == null ? null : step.getResultKey()).append(' ')
                    .append(step.getFieldDefinition() == null ? null : step.getFieldDefinition().getName()).append(' ')
                    .append(step.getArguments()).append('>');
        }
    }

    static class RandomCoercing implements Coercing<Object, Object> {
        private final String name;

        RandomCoercing(String name) {
            this.name = name;
        }

        @Override
        public Object serialize(Object value, GraphQLContext context, Locale locale) {
            Case run = context.get("case");
            run.log("serialize " + name + " " + show(value) + (run.stress ? "" : " nodes=" + run.nodeCount()));
            int roll = run.calm ? 1000 : pick(mix(run.seed, String.valueOf(show(value))), 70, 150);
            if (roll < 4) {
                throw new CoercingSerializeException("cannot serialize " + show(value));
            }
            if (roll < 5 && !run.stress) {
                throw new IllegalStateException("coercing failed " + show(value));
            }
            if (roll < 8) {
                return null;
            }
            if (roll < 10) {
                return run.later(show(value), null);
            }
            return "<" + show(value) + ">";
        }

        @Override
        public Object parseValue(Object input, GraphQLContext context, Locale locale) {
            context.<Case>get("case").log("parseValue " + name + " " + input);
            return "parsed " + input;
        }

        @Override
        public Object parseLiteral(Value<?> input, graphql.execution.CoercedVariables variables, GraphQLContext context, Locale locale) {
            Case run = context.get("case");
            if (run != null) {
                run.log("parseLiteral " + name);
            }
            return "literal " + (input instanceof StringValue ? ((StringValue) input).getValue() : input instanceof EnumValue ? ((EnumValue) input).getName() : input.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------------------------------------ the data

    /** The source of an object: a map (so that property fetchers work on it) whose values derive from a hash. */
    static class Source extends AbstractMap<String, Object> {
        final Case run;
        final long hash;
        final GraphQLObjectType type;

        Source(Case run, long hash, GraphQLObjectType type) {
            this.run = run;
            this.hash = hash;
            this.type = type;
        }

        @Override
        public Object get(Object key) {
            GraphQLFieldDefinition field = type.getFieldDefinition((String) key);
            run.log("get " + this + "." + key);
            return field == null ? null : run.fetchedUnchecked(mix(hash, field.getName()), field.getType());
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return Collections.emptySet();
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(hash);
        }

        @Override
        public String toString() {
            return type.getName() + "#" + Long.toHexString(hash & 0xffffff);
        }
    }

    /** A plain object, read through reflection. */
    public static class Bean {
        private final Case run;
        private final int number;
        private ExecutionStepInfo lastParent;
        public final String must = "must";

        Bean(Case run, int number) {
            this.run = run;
            this.number = number;
        }

        public String getEmail(DataFetchingEnvironment environment) {
            return "email " + seen(environment);
        }

        public String getSecret(DataFetchingEnvironment environment) {
            return "secret " + seen(environment);
        }

        public Object getScore(DataFetchingEnvironment environment) {
            seen(environment);
            return number == 2 ? Optional.empty() : number == 1 ? CompletableFuture.completedFuture(1.5) : (Object) 2.5;
        }

        public Object getKind(DataFetchingEnvironment environment) {
            seen(environment);
            return number == 0 ? null : number == 1 ? "NOT_AN_ENUM" : "CAT";
        }

        public int getN() {
            run.log("n of " + this);
            return number;
        }

        private String seen(DataFetchingEnvironment environment) {
            ExecutionStepInfo info = environment.getExecutionStepInfo();
            StringBuilder line = new StringBuilder("getter ").append(info.getPath()).append(" source=").append((Object) environment.getSource())
                    .append(" lc=").append((Object) environment.getLocalContext()).append(" field=").append(environment.getField().getName())
                    .append(" sameParent=").append(info.getParent() == lastParent);
            describe(info, line);
            lastParent = info.getParent();
            run.log(line.toString());
            return info.getPath().toString();
        }

        public String getId() {
            return "bean" + number;
        }

        public String name() {
            return number % 2 == 0 ? null : "name" + number;
        }

        public int getCount() {
            if (number == 3) {
                throw new IllegalStateException("bean failed");
            }
            return number;
        }

        @Override
        public String toString() {
            return "Bean" + number;
        }
    }

    /** Another class with the same properties, some of them read in another way. */
    public static class OtherBean extends Bean {
        OtherBean(Case run, int number) {
            super(run, number);
        }

        @Override
        public String getId() {
            return "other" + super.getId();
        }

        public Long getN(DataFetchingEnvironment environment) {
            return (long) getN();
        }
    }

    static class Box {
        final Object content;

        Box(Object content) {
            this.content = content;
        }

        @Override
        public String toString() {
            return "Box(" + show(content) + ")";
        }
    }

    static String show(Object value) {
        if (value instanceof CompletableFuture) {
            return "future";
        }
        if (value instanceof Object[]) {
            return show(Arrays.asList((Object[]) value));
        }
        if (value instanceof java.util.stream.BaseStream || value instanceof java.util.Iterator || value instanceof Publisher || value instanceof Flow.Publisher) {
            return "single use";
        }
        if (value instanceof Optional) {
            return "Optional[" + show(((Optional<?>) value).orElse(null)) + "]";
        }
        if (value instanceof DataFetcherResult) {
            DataFetcherResult<?> result = (DataFetcherResult<?>) value;
            return "Result[" + show(result.getData()) + " errors=" + result.getErrors().size() + " lc=" + result.getLocalContext() + "]";
        }
        if (value instanceof FieldValueInfo) {
            FieldValueInfo info = (FieldValueInfo) value;
            return info.getCompleteValueType() + ":" + show(info.getFieldValueObject()) + info.getFieldValueInfos().stream().map(ExecuteDriver::show).toList();
        }
        if (value instanceof ExecutionResult) {
            return "ExecutionResult";
        }
        if (value instanceof Collection) {
            return ((Collection<?>) value).stream().map(ExecuteDriver::show).toList().toString();
        }
        if (value instanceof Iterable) {
            return "iterable";
        }
        return String.valueOf(value);
    }

    // ------------------------------------------------------------------------------------------------ one execution

    /** One execution of the operation: the user code of the request and the record of what it observed. */
    static class Case {
        final GraphQLSchema[] schemas;
        GraphQLSchema schema;
        final Operation operation;
        final long seed;
        final String variant;
        final boolean stress;
        final boolean calm;
        final boolean synchronous;
        final boolean dataLoaders;
        final StringBuilder log = new StringBuilder();
        /** what user code may ask for long after it was given to it */
        final List<Supplier<DataFetchingEnvironment>> kept = new ArrayList<>();
        final List<Runnable> pending = new ArrayList<>();
        final Map<String, CompletableFuture<Object>> shared = new ConcurrentHashMap<>();
        final Random order;
        ExecutionInput input;
        String kind = "";
        int fetches;
        final int cancelAt;
        final int decideAt;
        final int limitAt;
        final boolean boxes;
        // counts everything user code is asked or told, so that the switches below can be made at any of these points
        int steps;
        final boolean switches;
        final boolean plain;

        Case(GraphQLSchema[] schemas, Operation operation, long seed, String variant, boolean stress) {
            this.schemas = schemas;
            this.schema = schemas[0];
            this.operation = operation;
            this.seed = seed;
            this.variant = variant;
            this.stress = stress;
            this.order = new Random(seed);
            this.calm = pick(seed, 1, 4) == 0;
            this.synchronous = !stress && pick(seed, 2, 4) == 0;
            this.dataLoaders = pick(seed, 3, 2) == 0;
            this.cancelAt = !stress && pick(seed, 4, 15) == 0 ? pick(seed, 5, 15) : -1;
            this.decideAt = !stress && pick(seed, 6, 20) == 0 ? pick(seed, 7, 8) : -1;
            this.limitAt = !stress && pick(seed, 9, 10) == 0 ? pick(seed, 14, 12) : -1;
            this.boxes = pick(seed, 8, 12) == 0;
            this.plain = Arrays.asList(OWN_PLAIN).contains(schemas[0]);
            this.switches = !stress && pick(seed, 17, 3) == 0;
        }

        void log(String line) {
            if (!stress) {
                log.append(line).append('\n');
                step();
            }
        }

        void mayIntercept(long place) {
            if (switches && pick(place, 65, 12) == 0) {
                log.append("switch: interceptor while fetching\n");
                input.getGraphQLContext().put(InputInterceptor.class, interceptor());
            }
        }

        void mayKeep(long place, Supplier<DataFetchingEnvironment> environment) {
            if (!stress && pick(place, 66, 8) == 0) {
                kept.add(environment);
            }
        }

        /** After its object was completed, or even the request, an environment still says what it said before. */
        private void askKept(Supplier<DataFetchingEnvironment> supplier) {
            DataFetchingEnvironment environment = supplier.get();
            StringBuilder line = new StringBuilder("kept ").append(show(environment.getSource())).append(" lc=").append((Object) environment.getLocalContext())
                    .append(" args=").append(selected(environment::getArguments)).append(' ').append(selected(() -> {
                        StringBuilder place = new StringBuilder();
                        describe(environment.getExecutionStepInfo(), place);
                        return place;
                    }));
            log(line.toString());
        }

        /** Any callback, or the caller between two of them, can change the settings of a running request. */
        private void step() {
            if (!switches || input == null) {
                return;
            }
            steps++;
            GraphQLContext context = input.getGraphQLContext();
            if (at(200, 2, 60)) {
                log.append("switch: cancel\n");
                input.cancel();
            }
            if (at(202, 2, 60)) {
                log.append("switch: partial results\n");
                context.put(CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL, true);
            }
            if (at(234, 4, 25)) {
                shareContext(context);
            }
            if (at(238, 4, 60)) {
                log.append("switch: cancel later\n");
                input.cancel();
            }
            if (at(204, 6, 60)) {
                log.append("switch: no partial results\n");
                context.put(CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL, false);
            }
            if (at(206, 3, 30)) {
                boolean on = pick(seed, 208, 4) != 0;
                log.append("switch: incremental ").append(on).append('\n');
                context.put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, on);
            }
            if (at(210, 6, 60)) {
                log.append("switch: decision\n");
                context.put(ConditionalNodeDecision.class, decision());
            }
            if (at(212, 6, 120)) {
                log.append("switch: no decision\n");
                context.delete(ConditionalNodeDecision.class);
            }
            if (at(214, 6, 60)) {
                log.append("switch: limit\n");
                context.put(ResultNodesInfo.MAX_RESULT_NODES, nodeCount() + pick(seed, 216, 6));
            }
            if (at(222, 4, 60)) {
                log.append("switch: interceptor\n");
                context.put(InputInterceptor.class, interceptor());
            }
            if (at(224, 8, 120)) {
                log.append("switch: no interceptor\n");
                context.delete(InputInterceptor.class);
            }
            if (at(226, 8, 60)) {
                log.append("switch: extensions builder\n");
                context.put(ExtensionsBuilder.class, ExtensionsBuilder.newExtensionsBuilder().addValue("own", steps));
            }
            if (at(228, 12, 60)) {
                log.append("switch: no extensions builder\n");
                context.delete(ExtensionsBuilder.class);
            }
            if (at(230, 6, 60)) {
                ExtensionsBuilder extensions = context.get(ExtensionsBuilder.class);
                log.append("switch: extension ").append(extensions == null ? null : extensions.getChangeCount()).append('\n');
                if (extensions != null) {
                    extensions.addValue("added", steps);
                }
            }
            if (at(232, 6, 60)) {
                log.append("switch: keys ").append(context.stream().map(entry -> entry.getKey() instanceof Class ? ((Class<?>) entry.getKey()).getSimpleName() : entry.getKey().toString()).sorted().toList())
                        .append(context.hasKey(ExtensionsBuilder.class)).append(context.hasKey(ResultNodesInfo.RESULT_NODES_INFO)).append('\n');
            }
        }

        /** Changes some of the values, and adds one of its own as others would. */
        private InputInterceptor interceptor() {
            return (value, type, context, locale) -> {
                log("intercept " + GraphQLTypeUtil.simplePrint(type) + " " + value);
                return value instanceof Integer && pick(mix(seed, value.toString()), 220, 2) == 0 ? (Object) ((Integer) value + 1) : value;
            };
        }

        /** Something else with the same context asks for partial results, usually another request with an input that was made from ours. */
        private void shareContext(GraphQLContext context) {
            context.put(CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL, true);
            switch (pick(seed, 236, 4)) {
                case 0 -> {
                    log.append("switch: own cancellation future\n");
                    context.put(CancellationConfig.CANCELLATION_FUTURE_KEY, input.getCancellationFuture());
                }
                case 1 -> {
                    // of a request that is cancelled apart from ours
                    log.append("switch: another cancellation future\n");
                    CompletableFuture<Void> cancellation = new CompletableFuture<>();
                    context.put(CancellationConfig.CANCELLATION_FUTURE_KEY, cancellation);
                    pending.add(() -> cancellation.complete(null));
                }
                default -> {
                    log.append("switch: another request with the context\n");
                    ExecutionResult result = GraphQL.newGraphQL(schema).build().execute(input.transform(other -> other.query("{ __typename }").variables(Map.of())));
                    log.append(result.toSpecification()).append('\n');
                }
            }
        }

        private boolean at(int salt, int oneIn, int bound) {
            return pick(seed, salt, oneIn) == 0 && steps == 1 + pick(seed, salt + 1, bound);
        }

        // ---- values

        Object fetchedUnchecked(long hash, GraphQLOutputType type) {
            try {
                return fetched(hash, type, null);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }

        Object fetched(long hash, GraphQLOutputType type, DataFetchingEnvironment environment) throws Exception {
            int count = stress ? 0 : fetches++;
            if (count == cancelAt) {
                log("cancel");
                input.cancel();
            }
            if (count == decideAt) {
                log("decide");
                input.getGraphQLContext().put(ConditionalNodeDecision.class, decision());
            }
            if (count == limitAt) {
                int limit = nodeCount() + pick(seed, 15, 6);
                log("limit " + limit);
                input.getGraphQLContext().put(ResultNodesInfo.MAX_RESULT_NODES, limit);
            } else if (limitAt >= 0 && count == limitAt + 6 && pick(seed, 16, 3) == 0) {
                log("no limit");
                input.getGraphQLContext().delete(ResultNodesInfo.MAX_RESULT_NODES);
            }
            log("nodes so far " + (stress ? 0 : nodeCount()));
            int roll = pick(hash, 10, 200);
            if (synchronous && (roll >= 100 && roll < 140 || roll >= 156 && roll < 190)) {
                return raw(hash, type);
            }
            if (calm && roll >= 140 && roll < 156) {
                return raw(hash, type);
            }
            if (roll < 100) {
                return raw(hash, type);
            } else if (roll < 110) {
                return CompletableFuture.completedFuture(raw(hash, type));
            } else if (roll < 136) {
                return later(raw(hash, type), null);
            } else if (roll < 140) {
                return later(result(hash, type), null);
            } else if (roll < 144) {
                throw failure(hash);
            } else if (roll < 147) {
                return CompletableFuture.failedFuture(failure(hash));
            } else if (roll < 152) {
                return later(null, failure(hash));
            } else if (roll < 156) {
                return result(hash, type);
            } else if (roll < 164) {
                String key = GraphQLTypeUtil.simplePrint(type) + pick(hash, 11, 2);
                return shared.computeIfAbsent(key, __ -> later(plain(mix(seed, key), type), null));
            } else if (roll < 180) {
                if (dataLoaders && environment != null) {
                    String name = pick(hash, 12, 3) == 0 ? "second" : "first";
                    // few keys, so that several fields share one future
                    Key key = new Key(mix(seed, pick(hash, 13, 4)), type);
                    CompletableFuture<Object> loaded = environment.<Key, Object>getDataLoader(name).load(key);
                    return pick(hash, 14, 5) == 0 ? loaded.thenApply(value -> value) : loaded;
                }
                return raw(hash, type);
            } else if (roll < 184) {
                return publisher(Arrays.asList(plain(hash, type)));
            } else if (roll < 186) {
                return org.reactivestreams.FlowAdapters.toFlowPublisher(publisher(Arrays.asList(plain(hash, type), plain(hash + 1, type))));
            } else if (roll < 188) {
                return later(raw(hash, type), null).minimalCompletionStage();
            }
            return result(hash, type);
        }

        /** what any user code can read while the request runs */
        int nodeCount() {
            ResultNodesInfo nodes = input.getGraphQLContext().get(ResultNodesInfo.RESULT_NODES_INFO);
            return nodes == null ? 0 : nodes.getResultNodesCount();
        }

        Exception failure(long hash) {
            return switch (pick(hash, 20, 5)) {
                case 0 -> new java.io.IOException("checked " + (hash & 0xff));
                case 1 -> new CompletionException(new IllegalArgumentException("wrapped " + (hash & 0xff)));
                case 2 -> stress ? new IllegalStateException("fetch") : new graphql.execution.AbortExecutionException("aborted " + (hash & 0xff));
                default -> new IllegalStateException("fetch " + (hash & 0xff));
            };
        }

        Object result(long hash, GraphQLOutputType type) {
            DataFetcherResult.Builder<Object> builder = DataFetcherResult.newResult().data(raw(hash, type));
            for (int i = pick(hash, 21, 3); i > 0 && !calm; i--) {
                GraphqlErrorBuilder<?> error = GraphqlErrorBuilder.newError().message("result error " + (hash & 0xff) + i);
                if (pick(hash, 22, 3) == 0) {
                    error.path(ResultPath.parse("/some/path"));
                }
                builder.error(error.build());
            }
            if (pick(hash, 23, 2) == 0) {
                builder.localContext("lc" + (hash & 0xff));
            }
            if (pick(hash, 24, 3) == 0 && !stress) {
                builder.extensions(Map.of("ext" + pick(hash, 25, 4), hash & 0xff));
            }
            return builder.build();
        }

        CompletableFuture<Object> later(Object value, Exception failure) {
            CompletableFuture<Object> future = new CompletableFuture<>();
            submit(() -> {
                if (failure != null) {
                    future.completeExceptionally(failure);
                } else {
                    future.complete(value);
                }
            });
            return future;
        }

        void submit(Runnable task) {
            if (stress) {
                POOL.execute(task);
            } else {
                pending.add(task);
            }
        }

        /** A value that can be used more than once. */
        Object plain(long hash, GraphQLType type) {
            if (type instanceof GraphQLNonNull) {
                return plain(hash, GraphQLTypeUtil.unwrapOne(type));
            }
            if (type instanceof GraphQLList) {
                List<Object> values = new ArrayList<>();
                for (int i = pick(hash, 30, 4); i > 0; i--) {
                    values.add(plain(mix(hash, i), GraphQLTypeUtil.unwrapOne(type)));
                }
                return values;
            }
            return raw(hash, type);
        }

        Object raw(long hash, GraphQLType type) {
            int roll = pick(hash, 31, 200);
            if (type instanceof GraphQLNonNull) {
                return roll < 4 && !calm ? null : present(mix(hash, 1), GraphQLTypeUtil.unwrapOne(type));
            }
            if (roll < 14) {
                return null;
            }
            if (roll < 18) {
                return Optional.ofNullable(roll == 14 ? null : present(hash, type));
            }
            if (roll < 20) {
                return Optional.ofNullable(boxed(mix(hash, 2), type));
            }
            if (roll < 50 && boxes) {
                return new Box(boxed(mix(hash, 2), type));
            }
            return present(hash, type);
        }

        /**
         * What an unboxer finds in a wrapper: a value, a future in any state, another wrapper, or something that only a data fetcher may return.  A failed
         * future makes the object fail without waiting for the others, which a stress run cannot compare.
         */
        private Object boxed(long hash, GraphQLType type) {
            return switch (pick(hash, 43, 14)) {
                case 0, 1 -> CompletableFuture.completedFuture(raw(hash, type));
                case 2 -> calm || stress ? null : CompletableFuture.failedFuture(failure(hash));
                case 3, 4 -> synchronous ? CompletableFuture.completedFuture(raw(hash, type)) : later(raw(hash, type), null);
                case 5 -> synchronous || calm || stress ? null : later(null, failure(hash));
                case 6 -> new CompletableFuture<Object>() {
                }.completeAsync(() -> raw(hash, type), Runnable::run);
                case 7 -> raw(hash, type);
                case 8 -> Optional.ofNullable(raw(hash, type));
                case 9 -> stress ? null : result(hash, (GraphQLOutputType) type);
                case 10 -> CompletableFuture.completedFuture(result(hash, (GraphQLOutputType) type));
                default -> present(hash, type);
            };
        }

        private Object present(long hash, GraphQLType type) {
            boolean wrong = !calm && pick(hash, 32, 50) == 0;
            if (type instanceof GraphQLList) {
                return wrong ? "not a list" : container(hash, GraphQLTypeUtil.unwrapOne(type));
            }
            if (type instanceof GraphQLEnumType) {
                List<?> values = ((GraphQLEnumType) type).getValues().stream().map(value -> value.getName()).toList();
                return wrong ? "NOT_AN_ENUM" : values.get(pick(hash, 33, values.size()));
            }
            if (type instanceof GraphQLScalarType) {
                int number = pick(hash, 34, 100);
                return switch (((GraphQLScalarType) type).getName()) {
                    case "Int" -> wrong ? "abc" : number % 10 == 0 ? (Object) Integer.toString(number) : number % 10 == 1 ? java.util.OptionalInt.of(number) : (Object) number;
                    case "Float" -> wrong ? "abc" : (Object) (number + 0.5);
                    case "Boolean" -> wrong ? "abc" : (Object) (number > 50);
                    default -> "s" + number;
                };
            }
            if (pick(hash, 35, plain ? 3 : 40) == 0) {
                int number = pick(hash, 36, 4);
                return pick(hash, 38, 3) == 0 ? new OtherBean(this, number) : new Bean(this, number);
            }
            if (type instanceof GraphQLObjectType) {
                return new Source(this, hash, (GraphQLObjectType) type);
            }
            List<GraphQLObjectType> implementations = type instanceof GraphQLInterfaceType ? schema.getImplementations((GraphQLInterfaceType) type)
                    : ((GraphQLUnionType) type).getTypes().stream().map(GraphQLObjectType.class::cast).toList();
            return implementations.isEmpty() ? "no type" : new Source(this, hash, implementations.get(pick(hash, 37, implementations.size())));
        }

        private Object container(long hash, GraphQLType elementType) {
            List<Object> values = new ArrayList<>();
            for (int i = pick(hash, 40, 5); i > 0; i--) {
                long element = mix(hash, i);
                values.add(pick(element, 41, 15) == 0 ? result(element, (GraphQLOutputType) elementType) : raw(element, elementType));
            }
            return switch (pick(hash, 42, 12)) {
                case 0 -> values.toArray();
                case 1 -> values.stream();
                case 2 -> values.iterator();
                case 3 -> new LinkedHashSet<>(values);
                case 4 -> (Iterable<Object>) values::iterator;
                case 5 -> Collections.unmodifiableList(values);
                default -> values;
            };
        }

        static class Key {
            final long hash;
            final GraphQLOutputType type;

            Key(long hash, GraphQLOutputType type) {
                this.hash = hash;
                this.type = type;
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof Key && ((Key) other).hash == hash && ((Key) other).toString().equals(toString());
            }

            @Override
            public int hashCode() {
                return Long.hashCode(hash);
            }

            @Override
            public String toString() {
                return GraphQLTypeUtil.simplePrint(type) + "~" + (hash & 0xfff);
            }
        }

        private CompletableFuture<List<Object>> load(String name, List<Key> keys) {
            log("batch " + name + " " + keys);
            List<Object> values = new ArrayList<>();
            for (Key key : keys) {
                values.add(!calm && pick(key.hash, 80, 12) == 0 ? new IllegalStateException("load " + key) : plain(mix(key.hash, key.toString()), key.type));
            }
            if (pick(seed, 81, 3) == 0) {
                CompletableFuture<List<Object>> future = new CompletableFuture<>();
                submit(() -> {
                    log("batch done " + name + " " + keys);
                    future.complete(values);
                });
                return future;
            }
            return CompletableFuture.completedFuture(values);
        }

        private DataLoaderRegistry registry() {
            DataLoaderRegistry registry = new DataLoaderRegistry();
            registry.register("first", DataLoaderFactory.<Key, Object>newDataLoader(keys -> load("first", keys)));
            registry.register("second", DataLoaderFactory.<Key, Object>newDataLoader(keys -> load("second", keys)));
            return registry;
        }

        // ---- publishers

        Object events(long hash, GraphQLOutputType type) {
            if (!calm && pick(hash, 90, 12) == 0) {
                throw new IllegalStateException("no events");
            }
            List<Object> events = new ArrayList<>();
            for (int i = 1 + pick(hash, 91, 3); i > 0; i--) {
                Object event = pick(hash + i, 92, 4) == 0 ? result(mix(hash, i), type) : raw(mix(hash, i), type);
                events.add(event == null ? new Source(this, mix(hash, i), schema.getQueryType()) : event);
            }
            Publisher<Object> publisher = publisher(events);
            return pick(hash, 93, 3) == 0 ? later(publisher, null) : publisher;
        }

        Publisher<Object> publisher(List<Object> values) {
            return subscriber -> subscriber.onSubscribe(new Subscription() {
                private int next;
                private boolean done;

                @Override
                public void request(long count) {
                    for (long i = 0; i < count && !done; i++) {
                        if (next < values.size()) {
                            Object value = values.get(next++);
                            if (value == null) {
                                done = true;
                                subscriber.onError(new IllegalStateException("null event"));
                            } else {
                                subscriber.onNext(value);
                            }
                        } else {
                            done = true;
                            subscriber.onComplete();
                        }
                    }
                }

                @Override
                public void cancel() {
                    log("publisher cancelled");
                    done = true;
                }
            });
        }

        // ---- the run

        private ConditionalNodeDecision decision() {
            return environment -> {
                String name = environment.getDirectivesContainer() instanceof Field ? ((Field) environment.getDirectivesContainer()).getName() : "fragment";
                log("decision " + name);
                return pick(mix(seed, name), 95, 4) != 0;
            };
        }

        String run() {
            Map<Object, Object> context = new HashMap<>();
            context.put("case", this);
            if (pick(seed, 100, 2) == 0) {
                context.put(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT, (java.util.function.Predicate<Object>) rule -> false);
            }
            int loaderMode = pick(seed, 101, 4);
            if (loaderMode == 0) {
                context.put(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING, true);
            } else if (loaderMode == 1) {
                context.put(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_EXHAUSTED_DISPATCHING, true);
            }
            if (!stress && pick(seed, 102, 15) == 0) {
                context.put(ResultNodesInfo.MAX_RESULT_NODES, 1 + pick(seed, 103, 30));
            }
            if (cancelAt >= 0 && pick(seed, 104, 2) == 0) {
                context.put(CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL, true);
            }
            // otherwise it may be switched on later
            if (operation.incremental && (!switches || pick(seed, 109, 2) == 0)) {
                context.put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, true);
            }
            if (!stress && pick(seed, 105, 20) == 0) {
                context.put(EngineRunningObserver.ENGINE_RUNNING_OBSERVER_KEY, (EngineRunningObserver) (id, ctx, state) -> log("engine " + state));
            }
            if (pick(seed, 106, 20) == 0) {
                context.put(ConditionalNodeDecision.class, decision());
            }
            if (pick(seed, 107, 15) == 0) {
                context.put(ResponseMapFactory.class.getName(), (ResponseMapFactory) (keys, values) -> {
                    log("map " + keys);
                    Map<String, Object> map = new TreeMap<>();
                    for (int i = 0; i < keys.size(); i++) {
                        map.put(keys.get(i), values.get(i));
                    }
                    return map;
                });
                GraphQL.unusualConfiguration(GraphQLContext.newContext().build());
            }
            Map<String, PreparsedDocumentEntry> documents = new ConcurrentHashMap<>();
            GraphQL graphQL = graphQL(documents);
            if (!variant.equals("cached")) {
                return once(graphQL, context, operation.variables);
            }
            // the same prepared document again and again, as a cache of documents does, with other variables in between
            Map<String, Object> flipped = new LinkedHashMap<>(operation.variables);
            flipped.replaceAll((name, value) -> value instanceof Boolean ? !(Boolean) value : value);
            Map<String, Object> changed = new LinkedHashMap<>(operation.variables);
            changed.replaceAll((name, value) -> value instanceof Boolean && name.startsWith("b") ? value : changed(value));
            if (stress) {
                return atOnce(graphQL, context, documents, List.of(operation.variables, flipped, changed, operation.variables, changed, flipped));
            }
            StringBuilder out = new StringBuilder();
            List<Map<String, Object>> requests = List.of(operation.variables, flipped, operation.variables, changed, flipped);
            for (Map<String, Object> variables : requests) {
                out.append("--- request\n").append(once(graphQL, new HashMap<>(context), variables));
            }
            String firstKind = kind;
            if (schemas[1] != null) {
                schema = schemas[1];
                GraphQL other = graphQL(documents);
                for (Map<String, Object> variables : requests.subList(0, 3)) {
                    out.append("--- other schema\n").append(once(other, new HashMap<>(context), variables));
                }
                schema = schemas[0];
                out.append("--- first schema again\n").append(once(graphQL, new HashMap<>(context), changed));
            }
            kind = firstKind;
            return out.toString();
        }

        /** Several requests that share a prepared document at the same time, each with its own data. */
        private String atOnce(GraphQL graphQL, Map<Object, Object> context, Map<String, PreparsedDocumentEntry> documents, List<Map<String, Object>> requests) {
            // the first two in turn, since only a document that is used again keeps anything
            StringBuilder out = new StringBuilder(once(graphQL, new HashMap<>(context), operation.variables));
            List<CompletableFuture<String>> outcomes = new ArrayList<>();
            for (Map<String, Object> variables : requests) {
                Case request = new Case(schemas, operation, seed, variant, true);
                GraphQL own = request.graphQL(documents);
                Map<Object, Object> ownContext = new HashMap<>(context);
                ownContext.put("case", request);
                outcomes.add(CompletableFuture.supplyAsync(() -> request.once(own, ownContext, variables), REQUESTS));
            }
            outcomes.forEach(outcome -> out.append("--- request\n").append(outcome.join()));
            return out.toString();
        }

        private static Object changed(Object value) {
            if (value instanceof Integer) {
                return ((Integer) value + 1) % 5;
            } else if (value instanceof Boolean) {
                return !(Boolean) value;
            } else if (value instanceof String && ((String) value).matches("s\\d")) {
                return "s" + (((String) value).charAt(1) - '0' + 1) % 5;
            } else if (value instanceof List) {
                return new ArrayList<>(((List<?>) value).stream().map(Case::changed).toList());
            } else if (value instanceof Map) {
                Map<Object, Object> map = new LinkedHashMap<>((Map<?, ?>) value);
                map.replaceAll((name, item) -> changed(item));
                return map;
            }
            return value;
        }

        ExecutionContext transformed(ExecutionContext context, ExecutionStrategy queryStrategy) {
            return context.transform(builder -> {
                builder.queryStrategy(queryStrategy);
                if (pick(seed, 143, 3) == 0) {
                    builder.localContext("transformed");
                }
                if (pick(seed, 144, 3) == 0) {
                    builder.propagapropagateErrorsOnNonNullContractFailureeErrors(false);
                }
            });
        }

        /** The validator of a context, one that also tells what it is asked, or the one that is there. */
        ExecutionStrategyParameters withValidator(ExecutionContext context, ExecutionContext own, ExecutionStrategyParameters parameters) {
            int roll = pick(seed, 145, 4);
            if (roll > 1) {
                return parameters;
            }
            return parameters.transform(builder -> builder.nonNullFieldValidator(roll == 0 ? new NonNullableFieldValidator(own) : new NonNullableFieldValidator(pick(seed, 146, 2) == 0 ? own : context) {
                @Override
                public <T> T validate(ExecutionStrategyParameters at, T result) {
                    log("validate " + at.getPath() + " " + (result == null));
                    return super.validate(at, result);
                }
            }));
        }

        void logErrors(ExecutionContext context, ExecutionContext own) {
            log("errors " + context.getErrors().stream().map(error -> error.getPath() + " " + error.getMessage()).toList() + ", " + own.getErrors().size() + " in the other context");
        }

        /** The fields that a strategy or instrumentation is given are those of one object, and it can replace them. */
        void mayReplaceFields(ExecutionStrategyParameters parameters) {
            if (stress || pick(seed, 220, 6) != 0 || pick(mix(seed, parameters.getPath().toString()), 221, 3) != 0) {
                return;
            }
            Map<String, MergedField> fields = parameters.getFields().getSubFields();
            List<MergedField> all = List.copyOf(fields.values());
            fields.replaceAll((key, field) -> {
                if (pick(mix(seed, key), 222, 2) == 0) {
                    return field;
                }
                Field other = all.get(pick(mix(seed, key), 223, all.size())).getSingleField();
                return MergedField.newMergedField(other.transform(builder -> builder.alias(key))).build();
            });
            log("replaced " + parameters.getPath() + " " + fields.values().stream().map(MergedField::getName).toList()
                    + parameters.getFields().getSubFieldsList().stream().map(MergedField::getName).toList() + parameters.getFields().keySet());
        }

        private GraphQL graphQL(Map<String, PreparsedDocumentEntry> documents) {
            DataFetcherExceptionHandler handler = exceptionHandler();
            GraphQL.Builder builder = GraphQL.newGraphQL(schema).defaultDataFetcherExceptionHandler(handler);
            switch (variant) {
                case "chained" -> builder.instrumentation(new ChainedInstrumentation(List.of(new SimplePerformantInstrumentation(), new SimplePerformantInstrumentation())));
                case "logging" -> builder.instrumentation(pick(seed, 110, 2) == 0 ? new Logging(this) : new ChainedInstrumentation(List.of(new Logging(this), new SimplePerformantInstrumentation())));
                case "fetching" -> builder.instrumentation(fetchLogging());
                case "tracing" -> builder.instrumentation(tracing());
                case "subclass" -> builder.queryExecutionStrategy(new LoggingStrategy(this, handler));
                case "cached" -> {
                    // the engine shares what it knows about a document between requests no matter how it executes them
                    if (pick(seed, 120, 4) == 0) {
                        builder.instrumentation(new Logging(this));
                    } else if (pick(seed, 120, 4) == 1) {
                        builder.queryExecutionStrategy(new LoggingStrategy(this, handler));
                    } else if (pick(seed, 120, 4) == 2) {
                        builder.instrumentation(fetchLogging());
                    }
                    builder.preparsedDocumentProvider((input, compute) -> CompletableFuture.completedFuture(documents.computeIfAbsent(input.getQuery(), query -> compute.apply(input))));
                }
                case "delegating" -> builder.queryExecutionStrategy(new DelegatingStrategy(this, handler)).mutationExecutionStrategy(new TransformingSerialStrategy(this, handler));
                default -> {
                    if (pick(seed, 141, 3) == 0) {
                        builder.instrumentation(new OperationLogging(this));
                    }
                    if (pick(seed, 111, 6) == 0) {
                        builder.mutationExecutionStrategy(new AsyncExecutionStrategy(handler));
                    } else if (pick(seed, 111, 6) == 1) {
                        builder.queryExecutionStrategy(new AsyncSerialExecutionStrategy(handler));
                    } else if (pick(seed, 111, 6) == 2) {
                        builder.subscriptionExecutionStrategy(new SubscriptionExecutionStrategy(handler));
                    } else if (pick(seed, 111, 6) == 3) {
                        // executes the root itself and leaves the objects below to the default
                        builder.mutationExecutionStrategy(new LoggingStrategy(this, handler));
                    }
                }
            }
            if (boxes) {
                builder.valueUnboxer(value -> {
                    if (value instanceof Box) {
                        log("unbox " + show(value));
                        if (!calm && !stress && pick(mix(seed, show(value)), 114, 40) == 0) {
                            throw new IllegalStateException("cannot unbox " + show(value));
                        }
                        return ((Box) value).content;
                    }
                    if (value == null && pick(seed, 115, 4) == 0) {
                        return pick(seed, 116, 2) == 0 ? CompletableFuture.completedFuture(null) : later("instead of null", null);
                    }
                    return DefaultValueUnboxer.unboxValue(value);
                });
            }
            return builder.build();
        }

        private Instrumentation tracing() {
            TracingInstrumentation.Options options = TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(pick(seed, 131, 3) != 0);
            return switch (pick(seed, 132, 6)) {
                case 0 -> new ChainedInstrumentation(List.of(new TracingInstrumentation(options), new SimplePerformantInstrumentation()));
                case 1 -> new TracingInstrumentation(options) {
                };
                default -> new TracingInstrumentation(options);
            };
        }

        private Instrumentation fetchLogging() {
            Instrumentation logging = pick(seed, 121, 3) == 0 ? new LegacyFetchLogging(this) : new FetchLogging(this);
            return pick(seed, 122, 2) == 0 ? logging : new ChainedInstrumentation(List.of(new SimplePerformantInstrumentation(), logging, new FetchLogging(this)));
        }

        private DataFetcherExceptionHandler exceptionHandler() {
            int kind = pick(seed, 112, 6);
            return new DataFetcherExceptionHandler() {
                @Override
                public CompletableFuture<DataFetcherExceptionHandlerResult> handleException(DataFetcherExceptionHandlerParameters parameters) {
                    log("handle " + parameters.getPath() + " " + describe(parameters.getException()) + " args=" + selected(parameters::getArgumentValues) + " at=" + parameters.getSourceLocation());
                    GraphQLError error = GraphqlErrorBuilder.newError(parameters.getDataFetchingEnvironment()).message("handled " + parameters.getException().getMessage()).build();
                    DataFetcherExceptionHandlerResult result = DataFetcherExceptionHandlerResult.newResult(error).build();
                    if (kind == 0) {
                        throw new IllegalStateException("handler failed");
                    }
                    if (kind == 1) {
                        CompletableFuture<DataFetcherExceptionHandlerResult> future = new CompletableFuture<>();
                        submit(() -> future.complete(result));
                        return future;
                    }
                    // a failed request does not wait for all of its fields, which a stress run cannot compare
                    if (kind == 2 && !stress) {
                        return CompletableFuture.failedFuture(new IllegalStateException("handler failed later"));
                    }
                    return CompletableFuture.completedFuture(result);
                }
            };
        }

        private String once(GraphQL graphQL, Map<Object, Object> context, Map<String, Object> variables) {
            log.setLength(0);
            pending.clear();
            shared.clear();
            kept.clear();
            fetches = 0;
            steps = 0;
            input = null;
            DataLoaderRegistry registry = dataLoaders ? registry() : null;
            ExecutionInput.Builder builder = ExecutionInput.newExecutionInput().query(operation.text).variables(variables).graphQLContext(context)
                    .root(new Source(this, seed, rootType())).localContext(pick(seed, 113, 3) == 0 ? "root context" : null);
            if (registry != null) {
                builder.dataLoaderRegistry(registry);
            }
            input = builder.build();
            if (context.containsKey(ResponseMapFactory.class.getName())) {
                GraphQL.unusualConfiguration(input.getGraphQLContext()).responseMapFactory().setFactory((ResponseMapFactory) context.get(ResponseMapFactory.class.getName()));
            }
            CompletableFuture<ExecutionResult> future;
            try {
                future = graphQL.executeAsync(input);
            } catch (Throwable e) {
                kind = "thrown";
                return log + "THROWN " + describe(e) + "\n";
            }
            log("returned " + future.isDone());
            future.whenComplete((result, failure) -> log("completed"));
            if (stress) {
                return awaited(future);
            }
            pump(future, registry);
            if (!future.isDone()) {
                kind = "hanging";
                return log + "HANGS\n";
            }
            StringBuilder out = new StringBuilder();
            try {
                ExecutionResult result = future.getNow(null);
                if (result == null) {
                    // what a failed request becomes when the engine state is observed
                    kind = "null result";
                    return log + "NULL RESULT\n";
                }
                kind = result.getErrors().isEmpty() ? result.getData() == null ? "no data" : "data" : result.getData() == null ? "errors" : "data and errors";
                if (!result.isDataPresent()) {
                    kind = "rejected";
                }
                render(result, out);
                if (result instanceof IncrementalExecutionResult) {
                    kind = "incremental";
                    subscribe(((IncrementalExecutionResult) result).getIncrementalItemPublisher(), item -> out.append("item ").append(renderSpecification(item.toSpecification())).append('\n'));
                } else if (result.getData() instanceof Publisher) {
                    kind = "events";
                    subscribe(result.<Publisher<ExecutionResult>>getData(), event -> {
                        out.append("event ");
                        render(event, out);
                    });
                }
                pump(null, registry);
            } catch (CompletionException e) {
                kind = "failed";
                out.append("FAILED ").append(describe(e)).append('\n');
            }
            List.copyOf(kept).forEach(this::askKept);
            ResultNodesInfo nodes = input.getGraphQLContext().get(ResultNodesInfo.RESULT_NODES_INFO);
            if (nodes != null) {
                out.append("nodes ").append(nodes.getResultNodesCount()).append(' ').append(nodes.isMaxResultNodesExceeded()).append('\n');
            }
            return log.append(out).toString();
        }

        private GraphQLObjectType rootType() {
            return operation.type.equals("mutation") ? schema.getMutationType() : operation.type.equals("subscription") ? schema.getSubscriptionType() : schema.getQueryType();
        }

        private void pump(CompletableFuture<?> future, DataLoaderRegistry registry) {
            boolean stalled = false;
            for (int i = 0; i < 100_000; i++) {
                if (!pending.isEmpty()) {
                    step();
                    if (!kept.isEmpty() && order.nextInt(4) == 0) {
                        askKept(kept.get(order.nextInt(kept.size())));
                    }
                    pending.remove(order.nextInt(pending.size())).run();
                    stalled = false;
                } else if (stalled || registry == null || (future != null && future.isDone())) {
                    return;
                } else {
                    log("stalled");
                    stalled = true;
                    registry.dispatchAll();
                }
            }
        }

        private <T> void subscribe(Publisher<T> publisher, java.util.function.Consumer<T> onNext) {
            publisher.subscribe(new Subscriber<>() {
                @Override
                public void onSubscribe(Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(T item) {
                    log("next");
                    onNext.accept(item);
                }

                @Override
                public void onError(Throwable failure) {
                    log("publisher failed " + describe(failure));
                }

                @Override
                public void onComplete() {
                    log("publisher complete");
                }
            });
        }

        private String awaited(CompletableFuture<ExecutionResult> future) {
            try {
                ExecutionResult result = future.get(5, TimeUnit.SECONDS);
                kind = result.getErrors().isEmpty() ? "data" : "data and errors";
                StringBuilder out = new StringBuilder();
                renderValue(result.getData() instanceof Publisher ? "publisher" : result.getData(), out, false);
                List<String> errors = new ArrayList<>(result.getErrors().stream().map(error -> renderSpecification(error.toSpecification())).toList());
                Collections.sort(errors);
                return out + "\n" + String.join("\n", errors) + "\n";
            } catch (TimeoutException e) {
                kind = "hanging";
                return "HANGS\n";
            } catch (Exception e) {
                kind = "failed";
                return "FAILED " + describe(e) + "\n";
            }
        }
    }

    static String describe(Throwable failure) {
        StringBuilder out = new StringBuilder();
        for (Throwable e = failure; e != null; e = e.getCause()) {
            out.append(e.getClass().getName()).append(": ").append(e.getMessage()).append(" / ");
        }
        return out.toString();
    }

    static String renderSpecification(Object value) {
        StringBuilder out = new StringBuilder();
        renderValue(value, out, false);
        return out.toString();
    }

    static void render(ExecutionResult result, StringBuilder out) {
        out.append(result.isDataPresent() ? "data " : "no data ");
        renderValue(result.getData() instanceof Publisher ? "publisher" : result.getData(), out, true);
        out.append('\n');
        for (GraphQLError error : result.getErrors()) {
            out.append("error ").append(error.getClass().getSimpleName()).append(' ').append(renderSpecification(error.toSpecification())).append('\n');
        }
        out.append("extensions ").append(result.getExtensions() == null ? null : new TreeMap<>(renderedKeys(result.getExtensions()))).append('\n');
    }

    private static Map<String, String> renderedKeys(Map<Object, Object> map) {
        Map<String, String> rendered = new HashMap<>();
        map.forEach((key, value) -> {
            String text = renderSpecification(value);
            rendered.put(String.valueOf(key), key.equals("tracing") ? TIMES.matcher(text).replaceAll("$1: ") : text);
        });
        return rendered;
    }

    /** With classes, because whether a list or map can be modified is observable. */
    private static void renderValue(Object value, StringBuilder out, boolean classes) {
        if (value instanceof Source) {
            out.append(value);
        } else if (value instanceof Map) {
            out.append(classes ? value.getClass().getSimpleName() : "").append('{');
            ((Map<?, ?>) value).forEach((key, item) -> {
                out.append(key).append(": ");
                renderValue(item, out, classes);
                out.append(", ");
            });
            out.append('}');
        } else if (value instanceof List) {
            out.append(classes ? value.getClass().getSimpleName() : "").append('[');
            for (Object item : (List<?>) value) {
                renderValue(item, out, classes);
                out.append(", ");
            }
            out.append(']');
        } else {
            out.append(value == null || value instanceof String ? "" : value.getClass().getSimpleName() + " ").append(value);
        }
    }

    // ------------------------------------------------------------------------------------------------ observers

    static class LoggingStrategy extends AsyncExecutionStrategy {
        private final Case run;

        LoggingStrategy(Case run, DataFetcherExceptionHandler handler) {
            super(handler);
            this.run = run;
        }

        @Override
        public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
            run.log("strategy execute " + parameters.getFields().getKeys());
            run.mayReplaceFields(parameters);
            return super.execute(context, parameters);
        }

        @Override
        protected Object executeObject(ExecutionContext context, ExecutionStrategyParameters parameters) {
            run.log("strategy executeObject " + parameters.getPath() + " " + parameters.getFields().getKeys() + " " + show(parameters.getSource()));
            run.mayReplaceFields(parameters);
            return super.executeObject(context, parameters);
        }

        @Override
        protected Object fetchField(ExecutionContext context, ExecutionStrategyParameters parameters) {
            run.log("strategy fetchField " + parameters.getPath() + " parent=" + (parameters.getParent() == null ? null : parameters.getParent().getPath()));
            return super.fetchField(context, parameters);
        }

        @Override
        protected FieldValueInfo completeValue(ExecutionContext context, ExecutionStrategyParameters parameters) {
            run.log("strategy completeValue " + parameters.getPath() + " " + parameters.getExecutionStepInfo().simplePrint() + " " + show(parameters.getSource()));
            FieldValueInfo info = super.completeValue(context, parameters);
            run.log("strategy completed " + parameters.getPath() + " " + show(info));
            return info;
        }
    }

    /** Hands over to a built-in strategy, but with another context than the one that the parameters were made for. */
    static class DelegatingStrategy extends ExecutionStrategy {
        private final Case run;
        private final AsyncExecutionStrategy delegate;

        DelegatingStrategy(Case run, DataFetcherExceptionHandler handler) {
            super(handler);
            this.run = run;
            this.delegate = new AsyncExecutionStrategy(handler);
        }

        @Override
        public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
            ExecutionContext own = run.transformed(context, delegate);
            return delegate.execute(own, run.withValidator(context, own, parameters)).whenComplete((result, failure) -> run.logErrors(context, own));
        }
    }

    static class TransformingSerialStrategy extends AsyncSerialExecutionStrategy {
        private final Case run;
        private final AsyncExecutionStrategy below;

        TransformingSerialStrategy(Case run, DataFetcherExceptionHandler handler) {
            super(handler);
            this.run = run;
            this.below = new AsyncExecutionStrategy(handler);
        }

        @Override
        public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
            ExecutionContext own = run.transformed(context, below);
            return super.execute(own, run.withValidator(context, own, parameters)).whenComplete((result, failure) -> run.logErrors(context, own));
        }
    }

    /** Only the operation as a whole, and it can cancel the request before the first field. */
    static class OperationLogging extends SimplePerformantInstrumentation {
        private final Case run;

        OperationLogging(Case run) {
            this.run = run;
        }

        @Override
        public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
            run.log("begin operation");
            if (!run.stress && pick(run.seed, 142, 3) == 0) {
                run.log("cancel before the first field");
                parameters.getExecutionContext().getGraphQLContext().<ExtensionsBuilder>get(ExtensionsBuilder.class).addValue("cancelled", true);
                run.input.cancel();
            }
            return new InstrumentationContext<>() {
                @Override
                public void onDispatched() {
                    run.log("operation dispatched");
                }

                @Override
                public void onCompleted(ExecutionResult result, Throwable failure) {
                    run.log("operation completed " + (result == null ? null : result.getErrors().size()) + " " + (failure == null ? null : describe(failure)));
                }
            };
        }
    }

    /** Watches nothing but the fetching of fields, by the two methods there are for that, and replaces some data fetchers. */
    static class FetchLogging extends SimplePerformantInstrumentation {
        final Case run;

        FetchLogging(Case run) {
            this.run = run;
        }

        int roll(InstrumentationFieldFetchParameters parameters, int salt, int bound) {
            return pick(mix(run.seed, parameters.getField().getName()), salt, bound);
        }

        void mayFail(InstrumentationFieldFetchParameters parameters, int salt) {
            if (!run.calm && !run.stress && roll(parameters, salt, 150) == 0) {
                throw new IllegalStateException("instrumentation failed " + salt);
            }
        }

        @Override
        public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            String name = parameters.getField().getName();
            boolean looks = roll(parameters, 130, 2) == 0;
            run.log("fetching " + name + " nodes=" + parameters.getExecutionContext().getResultNodesInfo().getResultNodesCount() + " trivial=" + parameters.isTrivialDataFetcher() + (looks ? " " + parameters.getExecutionStepInfo().getPath()
                    + " same=" + (parameters.getEnvironment() == parameters.getEnvironment()) + " " + show(parameters.getEnvironment().getSource()) : ""));
            mayFail(parameters, 131);
            if (roll(parameters, 132, 6) == 0) {
                return null;
            }
            return new FieldFetchingInstrumentationContext() {
                @Override
                public void onDispatched() {
                    run.log("dispatched " + name);
                    mayFail(parameters, 133);
                }

                @Override
                public void onFetchedValue(Object value) {
                    run.log("fetched " + name + " " + show(value) + " " + (value instanceof CompletableFuture && ((CompletableFuture<?>) value).isCompletedExceptionally()));
                    mayFail(parameters, 134);
                }

                @Override
                public void onExceptionHandled(DataFetcherResult<Object> result) {
                    run.log("handled " + name + " " + show(result));
                    mayFail(parameters, 135);
                }

                @Override
                public void onCompleted(Object result, Throwable failure) {
                    run.log("completed " + name + " " + show(result) + " " + describe(failure));
                    mayFail(parameters, 136);
                }
            };
        }

        @Override
        public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> fetcher, InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            run.log("instrument " + parameters.getField().getName());
            mayFail(parameters, 137);
            if (roll(parameters, 138, 3) != 0) {
                return fetcher;
            }
            return environment -> {
                run.log("instrumented " + environment.getExecutionStepInfo().getPath() + " " + (environment == parameters.getEnvironment()));
                return fetcher.get(environment);
            };
        }
    }

    static class LegacyFetchLogging extends SimplePerformantInstrumentation {
        private final Case run;

        LegacyFetchLogging(Case run) {
            this.run = run;
        }

        @Override
        public InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            String name = parameters.getExecutionStepInfo().getPath().toString();
            run.log("fetch begins " + name);
            return new InstrumentationContext<>() {
                @Override
                public void onDispatched() {
                    run.log("fetch dispatched " + name);
                }

                @Override
                public void onCompleted(Object result, Throwable failure) {
                    run.log("fetch completed " + name + " " + show(result) + " " + describe(failure));
                }
            };
        }
    }

    static class Logging implements Instrumentation {
        private final Case run;

        Logging(Case run) {
            this.run = run;
        }

        private class Context implements ExecutionStrategyInstrumentationContext {
            private final String name;

            Context(String name) {
                this.name = name;
                run.log("begin " + name);
            }

            @Override
            public void onDispatched() {
                run.log("dispatched " + name);
            }

            @Override
            public void onCompleted(ExecutionResult result, Throwable failure) {
                run.log("complete " + name + " " + show(result) + " " + describe(failure));
            }

            @Override
            public void onFieldValuesInfo(List<FieldValueInfo> infos) {
                run.log("infos " + name + " " + show(infos));
            }

            @Override
            public void onFieldValuesException() {
                run.log("infos failed " + name);
            }
        }

        private class ObjectContext implements ExecuteObjectInstrumentationContext, FieldFetchingInstrumentationContext2 {
            private final String name;

            ObjectContext(String name) {
                this.name = name;
                run.log("begin " + name);
            }

            @Override
            public void onDispatched() {
                run.log("dispatched " + name);
            }

            @Override
            public void onCompleted(Map<String, Object> result, Throwable failure) {
                run.log("complete " + name + " " + show(result) + " " + describe(failure));
            }

            @Override
            public void onFieldValuesInfo(List<FieldValueInfo> infos) {
                run.log("infos " + name + " " + show(infos));
            }

            @Override
            public void onFieldValuesException() {
                run.log("infos failed " + name);
            }
        }

        private interface FieldFetchingInstrumentationContext2 {
        }

        private class FieldContext implements FieldFetchingInstrumentationContext {
            private final String name;

            FieldContext(String name) {
                this.name = name;
                run.log("begin " + name);
            }

            @Override
            public void onDispatched() {
                run.log("dispatched " + name);
            }

            @Override
            public void onCompleted(Object result, Throwable failure) {
                run.log("complete " + name + " " + show(result) + " " + describe(failure));
            }

            @Override
            public void onFetchedValue(Object value) {
                run.log("fetched " + name + " " + show(value));
            }

            @Override
            public void onExceptionHandled(DataFetcherResult<Object> result) {
                run.log("handled " + name + " " + show(result));
            }
        }

        @Override
        public ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            run.mayReplaceFields(parameters.getExecutionStrategyParameters());
            return new Context("strategy " + parameters.getExecutionStrategyParameters().getFields().getKeys());
        }

        @Override
        public ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            run.mayReplaceFields(parameters.getExecutionStrategyParameters());
            return new ObjectContext("object " + parameters.getExecutionStrategyParameters().getPath() + " " + parameters.getExecutionStrategyParameters().getFields().getKeys());
        }

        @Override
        public InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return new FieldContext("deferred " + parameters.getField().getName());
        }

        @Override
        public InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return new Context("event " + parameters.getField().getName());
        }

        @Override
        public InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return new FieldContext("field " + parameters.getExecutionStepInfo().getPath() + " " + parameters.getField().getName());
        }

        @Override
        public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            return new FieldContext("fetching " + parameters.getExecutionStepInfo().getPath() + " trivial=" + parameters.isTrivialDataFetcher());
        }

        @Override
        public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            return new FieldContext("completion " + parameters.getExecutionStepInfo().getPath() + " " + show(parameters.getFetchedObject()));
        }

        @Override
        public InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            return new FieldContext("list " + parameters.getExecutionStepInfo().getPath());
        }

        @Override
        public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> fetcher, InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            run.log("instrument " + parameters.getField().getName());
            return fetcher;
        }
    }
}

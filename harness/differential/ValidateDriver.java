import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.ParseAndValidate;
import graphql.Scalars;
import graphql.execution.CoercedVariables;
import graphql.execution.InputValueLimits;
import graphql.execution.values.InputInterceptor;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.AstPrinter;
import graphql.language.Definition;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.IntValue;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolver;
import graphql.schema.idl.FieldWiringEnvironment;
import graphql.schema.idl.InterfaceWiringEnvironment;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.ScalarInfo;
import graphql.schema.idl.ScalarWiringEnvironment;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.UnionWiringEnvironment;
import graphql.schema.idl.WiringFactory;
import graphql.schema.visibility.BlockedFields;
import graphql.schema.visibility.GraphqlFieldVisibility;
import graphql.validation.OperationValidationRule;
import graphql.validation.QueryComplexityLimits;
import graphql.validation.ValidationError;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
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
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Cases for validation and input coercion. A seeded random walk over a schema writes operations, most of them valid and
 * some with injected mistakes. {@code validate} compares the complete error lists; {@code validateCoercion} executes them
 * with fetchers that echo their arguments and with custom scalars that log every call.
 */
class ValidateDriver {
    /**
     * Everything observed while one case runs. Each case runs on a single thread.
     */
    static final ThreadLocal<StringBuilder> LOG = ThreadLocal.withInitial(StringBuilder::new);
    private static final ThreadLocal<Object[]> LAST_SCHEMA = new ThreadLocal<>();
    private static final Locale[] LOCALES = {Locale.ENGLISH, Locale.ENGLISH, Locale.GERMAN, Locale.ROOT, new Locale("hi", "IN")};

    static final String RICH_SDL = """
            type Query { echo(int: Int, float: Float = 1.5, str: String! = "d", bool: Boolean, id: ID, color: Color = RED, any: Any, req: Any!): Node
              deep(input: Deep, inputs: [Deep!]!, matrix: [[Int!]]): Node
              one(one: One, ones: [One!], wrap: Wrap): Pet  list(ids: [ID!]! = ["a", "b"], colors: [Color!], anys: [Any]): [Node!]
              many(a: Any, b: [Any!], c: Any! = "c", d: Deep = {n: 1, any: "dd"}, e: Color!, f: Int! = 3): String pets(first: Int! = 2): [Pet] any: Any pet: Pet }
            type Mutation { set(input: Deep!): Node inc(by: Int! = 1): Int }
            type Subscription { events(filter: Deep): Node ticks: Int }
            scalar Any  enum Color { RED GREEN BLUE }
            input Deep { n: Int! any: Any req: String! = "r" list: [Deep!] color: Color = GREEN colors: [Color] self: Deep one: One anys: [Any!] = ["x", 1] f: Float id: ID }
            input One @oneOf { a: Int b: String c: One d: Deep e: [Int!] }
            input Wrap { one: One! list: [One] name: String }
            interface Node { id: ID! name(upper: Boolean, any: Any = "n"): String node: Node nodes(first: Int): [Node] }
            interface Named { name(upper: Boolean, any: Any = "n"): String }
            type A implements Node & Named { id: ID! name(upper: Boolean, any: Any = "n"): String node: A nodes(first: Int): [Node] x: Int same: Int extra(in: Deep): Color }
            type B implements Node { id: ID! name(upper: Boolean, any: Any = "n"): String node: Node nodes(first: Int): [Node] x: String same: Int! list: [Int] pet: Pet }
            union Pet = A | B | C  type C { x: [Int] same: Float a: A c: C }
            directive @tag(name: String!, any: Any = 5, deep: Deep) repeatable on FIELD | FRAGMENT_SPREAD | INLINE_FRAGMENT | QUERY | FRAGMENT_DEFINITION | VARIABLE_DEFINITION
            directive @once(n: [Int!]) on FIELD | QUERY | MUTATION | SUBSCRIPTION | VARIABLE_DEFINITION
            """;

    private static final InputInterceptor INTERCEPTOR = (value, type, context, locale) -> {
        LOG.get().append("intercept ").append(render(value)).append(' ').append(GraphQLTypeUtil.simplePrint(type)).append('\n');
        return value instanceof Integer && type instanceof GraphQLScalarType ? (Object) ((Integer) value + 1) : value;
    };

    static String validate(String text, int round, long seed) {
        Random random = random(seed, round);
        GraphQLSchema schema = schema(text, seed);
        if (schema == null) {
            return "no schema";
        }
        Generator generator = new Generator(schema, random, random.nextInt(3) == 0 ? 0 : random.nextInt(12), round % 2 == 1);
        String query = generator.document();
        Document document = parse(query, random);
        document = random.nextInt(12) == 0 ? shareNodes(document, random) : document;
        QueryComplexityLimits limits = limits(random);
        Predicate<OperationValidationRule> rules = rules(random);
        Locale locale = LOCALES[random.nextInt(LOCALES.length)];
        GraphQLContext context = random.nextInt(4) == 0 ? null
                : GraphQLContext.newContext().of("k", 1, ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, random.nextBoolean()).build();
        LOG.get().setLength(0);
        String outcome;
        try {
            outcome = errors(ParseAndValidate.validate(schema, document, rules, locale, limits, context));
        } catch (Throwable e) {
            outcome = "threw " + e.getClass().getName() + " " + stable(String.valueOf(e.getMessage()));
        }
        return (outcome.isEmpty() ? "valid" : outcome.startsWith("threw") ? "threw" : "invalid") + "\n" + query + "\n" + stable(outcome) + "\n" + LOG.get();
    }

    /**
     * Only about merging: few names, many fragments that repeat each other's fields, and types that overlap in part.
     */
    static String merging(int round, long seed) {
        Random random = random(seed, round);
        GraphQLSchema schema = schema(MERGING_SDL, 1_000_003);
        int fragments = random.nextInt(9);
        int width = 1 + random.nextInt(4);
        // the walk is mostly valid if a response name nearly always stands for the same field
        int aliases = random.nextInt(4) == 0 ? 30 : random.nextInt(3);
        int cycles = random.nextInt(6) == 0 ? 10 : 0;
        int randomArguments = random.nextInt(3) == 0 ? 40 : 0;
        StringBuilder query = new StringBuilder();
        int operations = 1 + random.nextInt(3);
        for (int i = 0; i < operations; i++) {
            query.append("query O").append(i).append(randomArguments > 0 && random.nextInt(3) == 0 ? mergingFieldsWithArguments(random)
                    : mergingSelections(random, "Query", fragments, -1, 1 + random.nextInt(5), width, aliases, cycles, randomArguments));
        }
        for (int i = 0; i < fragments; i++) {
            query.append("fragment F").append(i).append(" on ").append(MERGING_FRAGMENT_TYPES[i])
                    .append(mergingSelections(random, MERGING_FRAGMENT_TYPES[i], fragments, i, 1 + random.nextInt(3), width, aliases, cycles, randomArguments));
        }
        Document document = parse(query.toString(), random);
        document = random.nextInt(10) == 0 ? shareNodes(document, random) : document;
        String outcome;
        try {
            outcome = errors(ParseAndValidate.validate(schema, document, random.nextInt(8) == 0 ? rules(random) : rule -> true, Locale.ENGLISH, limits(random), null));
        } catch (Throwable e) {
            outcome = "threw " + e.getClass().getName() + " " + e.getMessage();
        }
        boolean conflict = outcome.contains("FieldsConflict");
        return (outcome.isEmpty() ? "valid" : conflict ? "conflict" : outcome.startsWith("threw") || outcome.startsWith("Max") ? "limit" : "invalid") + "\n" + query + "\n" + outcome;
    }

    private static final String MERGING_SDL = """
            type Query { i: I  j: J  u: U  a: A  b: B  s: String }
            type Mutation { i: I  j: J  a: B  s: Int }
            interface I { i: I  s: String  n: Int!  l: [I] }
            interface J { j(x: Int, y: String): J  text(x: Int, y: String): String  s: String }
            union U = A | B | C
            type A implements I & J { i: I  j(x: Int, y: String): J  s: String  n: Int!  l: [I]  a: A  d: String  e: Color  text(x: Int, y: String): String }
            type B implements I { i: B  s: String  n: Int!  l: [I]  a: A  d: Int  e: Color! }
            type C implements J { j(x: Int, y: String): J  s: String  a: B  d: [String]  e: Other  text(x: Int, y: String): String }
            enum Color { RED }  enum Other { RED }
            """;
    private static final String[] MERGING_FRAGMENT_TYPES = {"I", "A", "B", "U", "I", "J", "C", "A", "I"};
    private static final Map<String, List<String>> MERGING_FIELDS = Map.of(
            "Query", List.of("i I", "i I", "j J", "u U", "a A", "b B", "s"), "I", List.of("i I", "s", "n", "l I"), "J", List.of("j J", "s", "j(x: 1) J"),
            "U", List.of("__typename"), "A", List.of("i I", "j J", "s", "n", "l I", "a A", "d", "e"), "B", List.of("i B", "s", "n", "l I", "a A", "d", "e"),
            "C", List.of("j J", "s", "a B", "d", "e", "j(x: 1, y: \"y\") J"));
    private static final Map<String, List<String>> MERGING_RELATED = Map.of("Query", List.of("Query"), "I", List.of("A", "B", "I", "U", "J"),
            "J", List.of("A", "C", "J", "U", "I"), "U", List.of("A", "B", "C", "I", "J"), "A", List.of("A", "I", "J", "U"), "B", List.of("B", "I", "U"), "C", List.of("C", "J", "U"));

    private static String mergingSelections(Random random, String type, int fragments, int current, int depth, int width, int aliases, int cycles, int randomArguments) {
        StringBuilder out = new StringBuilder(" { ");
        for (int i = 1 + random.nextInt(width); i > 0; i--) {
            int kind = random.nextInt(10);
            if (kind < 3 && !type.equals("Query") && fragments > 0) {
                int fragment = random.nextInt(100) < cycles ? random.nextInt(fragments) : current + 1 + random.nextInt(3);
                if (fragment < fragments && MERGING_RELATED.get(type).contains(MERGING_FRAGMENT_TYPES[fragment])) {
                    out.append("...F").append(fragment).append(' ');
                }
            } else if (kind < 5 && depth > 0) {
                List<String> related = MERGING_RELATED.get(type);
                String condition = related.get(random.nextInt(related.size()));
                out.append("... on ").append(condition).append(mergingSelections(random, condition, fragments, current, depth - 1, width, aliases, cycles, randomArguments));
            } else {
                List<String> fields = MERGING_FIELDS.get(type);
                String[] field = fields.get(random.nextInt(fields.size())).split(" (?=[A-Z])");
                if (field.length == 1 || depth > 0) {
                    boolean withArguments = field[0].startsWith("j") && random.nextInt(100) < randomArguments;
                    out.append(random.nextInt(100) < aliases ? List.of("s: ", "i: ", "x: ").get(random.nextInt(3)) : "").append(withArguments ? "j" + mergingArguments(random) : field[0]);
                    out.append(field.length == 1 ? " " : mergingSelections(random, field[1], fragments, current, depth - 1, width, aliases, cycles, randomArguments));
                }
            }
        }
        return out.append("__typename } ").toString();
    }

    /**
     * One response name on object types and interfaces in any order, with little else that could be reported.
     */
    private static String mergingFieldsWithArguments(Random random) {
        boolean leaves = random.nextBoolean();
        StringBuilder out = new StringBuilder(" { u { ");
        for (int i = 2 + random.nextInt(3); i > 0; i--) {
            out.append("... on ").append(List.of("A", "C", "J").get(random.nextInt(3))).append(leaves ? " { t: text" : " { j").append(mergingArguments(random)).append(leaves ? "} " : " { s } } ");
        }
        return out.append("} } ").toString();
    }

    /**
     * Names may repeat, with the same or another value, which makes the comparison of two fields depend on their order.
     */
    private static String mergingArguments(Random random) {
        List<String> arguments = List.of("x: 1", "x: 1", "y: \"y\"", "y: \"y\"", "x: 2");
        StringBuilder out = new StringBuilder("(");
        for (int i = random.nextInt(4) == 0 ? 3 : 2; i > 0; i--) {
            out.append(arguments.get(random.nextInt(arguments.size()))).append(' ');
        }
        return out.append(')').toString();
    }

    /**
     * Whether the time for a document of repeated fields grows much faster than the document. This measures, so use a corpus
     * of one document, which runs the rounds one by one.
     */
    static String scaling(int round, long seed) {
        Random random = random(seed, round);
        GraphQLSchema schema = schema(MERGING_SDL, 1_000_003);
        int names = List.of(1, 2, 3, 8, 9, 40).get(random.nextInt(6));
        boolean blocks = random.nextBoolean();
        int kind = random.nextInt(6);
        String shape = "names=" + names + " blocks=" + blocks + " kind=" + kind;
        int size = 10_000;
        scalingTime(schema, scalingQuery(size, names, blocks, kind), 5);
        long small = scalingTime(schema, scalingQuery(size, names, blocks, kind), 5);
        long large = scalingTime(schema, scalingQuery(4 * size, names, blocks, kind), 3);
        // 4 if linear and 16 if quadratic; short times are mostly noise
        return (large > 60_000_000 && large > 9 * small ? "superlinear" : "linear") + "\n" + shape;
    }

    private static long scalingTime(GraphQLSchema schema, String query, int attempts) {
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(builder -> builder.maxTokens(10_000_000).maxWhitespaceTokens(10_000_000).maxCharacters(100_000_000));
        long best = Long.MAX_VALUE;
        for (int i = 0; i < attempts; i++) {
            Document document = Parser.parse(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build());
            long start = System.nanoTime();
            ParseAndValidate.validate(schema, document, rule -> true, Locale.ENGLISH, QueryComplexityLimits.NONE, null);
            best = Math.min(best, System.nanoTime() - start);
        }
        return best;
    }

    private static String scalingQuery(int size, int names, boolean blocks, int kind) {
        StringBuilder fields = new StringBuilder();
        for (int i = 0; i < size; i++) {
            String name = "n" + (blocks ? (int) ((long) i * names / size) : i % names) + ": ";
            fields.append(switch (kind) {
                case 0, 1 -> name + "s ";
                case 2 -> name + "j(x: 1, y: \"y\") { s } ";
                case 3 -> "... on " + (i % 2 == 0 ? "A" : "B") + " { " + name + "s } ";
                case 4 -> "... on " + (i % 3 == 0 ? "I" : "A") + " { " + name + "i { s } } ";
                default -> name + "i { __typename } ";
            });
        }
        return switch (kind) {
            case 0, 2 -> "{ " + fields + "}";
            case 1 -> "{ a: a { ...F } b: a { s ...F } c: a { n ...F } } fragment F on A { " + fields + "}";
            case 5 -> "{ a { " + fields + "} }";
            default -> "{ u { " + fields + "} }";
        };
    }

    /**
     * Small documents that expand to far more fields than a server can visit, or nest deeper than its stack allows, so that
     * only the limits stop them. Compares the errors, and whether they come in reasonable time and with little of the stack.
     */
    static String limits(int round, long seed) {
        Random random = random(seed, round);
        boolean deep = random.nextInt(3) == 0;
        // without limits the time is exponential in any build, so only for a single path of fields
        boolean unlimited = deep && random.nextInt(3) == 0;
        String query = deep ? deepQuery(random, unlimited ? 20 + random.nextInt(230) : 20 + random.nextInt(400)) : explodingQuery(random);
        GraphQLSchema schema = schema(LIMITS_SDL, 1_000_003);
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(builder -> builder.maxTokens(1_000_000).maxWhitespaceTokens(1_000_000));
        Document document = Parser.parse(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build());
        QueryComplexityLimits limits = unlimited ? QueryComplexityLimits.NONE : random.nextInt(3) > 0 ? null
                : QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(1 + random.nextInt(20_000)).maxDepth(1 + random.nextInt(100)).build();
        String[] outcome = new String[1];
        // nearly twice what the baseline needs before the JVM compiles it, for as many levels as it visits
        int stack = 30 + (unlimited ? 250 : 100) / 2;
        long start = System.nanoTime();
        withStack(deep ? stack : 0, () -> {
            try {
                outcome[0] = errors(ParseAndValidate.validate(schema, document, rule -> true, Locale.ENGLISH, limits, null));
            } catch (Throwable e) {
                outcome[0] = "threw " + e.getClass().getName() + " " + e.getMessage();
            }
        });
        long millis = (System.nanoTime() - start) / 1_000_000;
        String kind = outcome[0].isEmpty() ? "valid" : outcome[0].startsWith("threw") ? "threw" : outcome[0].startsWith("Max") ? "limit" : "conflict";
        return (deep ? "deep " : "wide ") + kind + (millis > 2_000 ? " slow" : "") + "\n" + query + "\n" + outcome[0];
    }

    private static final int STACK = 1000;

    /**
     * Runs the task in a thread that has about so many KB of its stack left. Threads that are that small do not exist, so this
     * fills a larger stack first.
     */
    private static void withStack(int kilobytes, Runnable task) {
        int calls = 0;
        if (kilobytes > 0) {
            // how many calls fill the stack depends on what is compiled by now
            int tooMany = 60_000;
            while (tooMany - calls > 16) {
                int middle = (calls + tooMany) / 2;
                boolean[] fits = {false};
                inThread(() -> {
                    try {
                        fill(middle, () -> fits[0] = true);
                    } catch (StackOverflowError e) {
                        // too many
                    }
                });
                calls = fits[0] ? middle : calls;
                tooMany = fits[0] ? tooMany : middle;
            }
            calls = (int) ((long) calls * (STACK - kilobytes) / STACK);
        }
        int count = calls;
        inThread(() -> fill(count, task));
    }

    private static int fill(int calls, Runnable task) {
        if (calls == 0) {
            task.run();
            return 0;
        }
        return 1 + fill(calls - 1, task);
    }

    private static void inThread(Runnable task) {
        Thread thread = new Thread(null, task, "stack", STACK * 1024L);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String LIMITS_SDL = """
            type Query { u: U  i: I  t: T }
            union U = A | B  interface I { u: U  i: I  t: T  s: String }
            type A implements I { u: U  i: I  t: T  s: String }  type B implements I { u: U  i: I  t: T  s: String }
            type T { t: T  s: String  n: Int }
            """;

    /**
     * Fragments as the states of an automaton that reads a path of response names. It is in several states at once, and many
     * sets of states can be reached: a check that remembers what it saw for each set still takes exponential time.
     */
    private static String explodingQuery(Random random) {
        int levels = 2 + random.nextInt(random.nextInt(3) == 0 ? 95 : 24);
        int chains = 1 + random.nextInt(3);
        // fields on two object types only have to have the same shape, which is another walk than the one for a single type
        String fields = List.of("r: t { %s }", "... on A { r: t { %s } } ... on B { r: t { %s } }", "... on A { r: t { %s } } ... on I { r: t { %s } }",
                "... on A { r: t { %s } } ... on B { r: t { %s } } ... on I { r: t { %s } }").get(random.nextInt(4));
        StringBuilder query = new StringBuilder("{ u { ").append(fields.startsWith("r") ? "... on I { " + fields + " }" : fields).append(" } }");
        for (int at = query.indexOf("%s"); at >= 0; at = query.indexOf("%s")) {
            StringBuilder spreads = new StringBuilder();
            for (int chain = 0; chain < chains; chain++) {
                spreads.append(chain == 0 || random.nextInt(4) > 0 ? "...F" + chain + "x0 " : "");
            }
            query.replace(at, at + 2, spreads.toString());
        }
        int restart = random.nextInt(3);
        for (int chain = 0; chain < chains; chain++) {
            for (int i = 0; i < levels; i++) {
                query.append(" fragment F").append(chain).append('x').append(i).append(" on T {");
                for (String name : List.of("a", "b")) {
                    query.append(' ').append(name).append(": t { ...F").append(chain).append('x').append(i + 1);
                    if (chain + 1 < chains && (name.equals("a") ? random.nextInt(8) > 0 : random.nextInt(8) == 0)) {
                        query.append(" ...F").append(chain + 1).append('x').append(Math.min(restart, levels));
                    }
                    query.append(" }");
                }
                query.append(" }");
            }
            query.append(" fragment F").append(chain).append('x').append(levels).append(" on T { z: ").append(random.nextInt(12) == 0 ? "n" : "s").append(" }");
        }
        return query.toString();
    }

    private static String deepQuery(Random random, int levels) {
        String fields = List.of("u { %s }", "i { %s }", "... on A { u { %s } }", "... on A { u { %s } } ... on B { u { %s } }",
                "... on A { i { %s } } ... on B { i { %s } }", "... on A { u { %s } } ... on I { u { %s } }").get(random.nextInt(6));
        String type = fields.contains("i {") ? "I" : "U";
        fields = fields.startsWith("u") ? "... on I { " + fields + " }" : fields;
        StringBuilder query = new StringBuilder("{ ").append(type.equals("I") ? "i" : "u").append(" { ...F0 } }");
        for (int i = 0; i < levels; i++) {
            query.append(" fragment F").append(i).append(" on ").append(type).append(" { ").append(fields.replace("%s", "...F" + (i + 1))).append(" }");
        }
        return query.append(" fragment F").append(levels).append(" on ").append(type).append(" { __typename }").toString();
    }

    /**
     * Documents in which something long is met in many places, or in which work is wasted before an error is found. The first
     * line is the time it took and how much longer it may take in the other build because of the size of the document, which
     * {@link Differential} compares between the builds. Use a corpus of one document.
     */
    static String cost(int round, long seed) {
        Random random = random(seed, round);
        int kind = random.nextInt(18);
        GraphQLSchema schema = schema(kind == 12 ? LIMITS_SDL : COST_SDL, 1_000_003);
        if (kind == 15 || random.nextInt(8) == 0) {
            schema = withSlowVisibility(schema);
        }
        String query = switch (kind) {
            case 0 -> "{ " + repeat(1 + random.nextInt(1500), i -> "p" + i + ": t { ...X o" + i + ": n } ") + "} fragment X on T { " + costlyFields(random) + "}";
            case 1 -> automaton(1 + random.nextInt(11), costlyFields(random));
            case 2 -> "{ t { " + costlyFields(random) + (random.nextBoolean() ? costlyFields(random) : "k: g ") + "} }";
            case 3 -> unionOfAutomatons(random);
            case 4 -> repeat(1 + random.nextInt(1500), i -> "query O" + i + " { t { ...X o: n } } ") + "fragment X on T { " + costlyFields(random) + (random.nextBoolean() ? "k: n " : "") + "}";
            case 5 -> "{ u { " + repeat(1 + random.nextInt(8), i -> "... on U" + i + " { r: t { ...X } } ") + "} ts { ...X } } fragment X on T { " + costlyFields(random) + "}";
            case 6 -> objectTypeLast(random);
            case 7 -> exceededByTheFirstObjectType(random);
            case 8 -> metAgainOutsideObjectTypes(random);
            case 9 -> manyObjectTypes(random);
            case 10 -> automatonOnObjectTypes(random);
            case 11 -> spreadsInAnyOrder(random);
            case 12 -> explodingQuery(random);
            case 13 -> null;
            case 14 -> longFragmentNames(random);
            case 15 -> nestedSpreadsInAnyOrder(random);
            default -> null;
        };
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(builder -> builder.maxTokens(10_000_000).maxWhitespaceTokens(10_000_000).maxCharacters(100_000_000));
        if (kind >= 16) {
            return costOfLongNames(random, options);
        }
        if (query == null) {
            return costOfVariables(random, options);
        }
        Document document = Parser.parse(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build());
        // without any limit some take exponential time in both builds
        QueryComplexityLimits limits = switch (random.nextInt(kind == 12 ? 5 : 6)) {
            case 0, 1, 2 -> null;
            case 3 -> raisedLimits(200_000);
            case 4 -> raisedLimits(kind == 12 ? 50_000 : 1_000_000);
            default -> QueryComplexityLimits.NONE;
        };
        long start = cpuTime();
        List<ValidationError> errors = ParseAndValidate.validate(schema, document, rule -> true, Locale.ENGLISH, limits, null);
        long time = cpuTime() - start;
        String outcome = errors(errors);
        return time + " " + allowance(query) + "\nkind " + (char) ('A' + kind) + (outcome.isEmpty() ? " valid" : outcome.startsWith("Max") ? " limit" : outcome.contains("FieldsConflict") ? " conflict" : " invalid")
                + "\n" + shortened(query) + "\n" + outcome;
    }

    /**
     * About half of what it takes to parse the document.
     */
    private static long allowance(String query) {
        return 500_000 + 300L * query.chars().filter(character -> character == ' ').count();
    }

    private static QueryComplexityLimits raisedLimits(int maxMergedFieldCount) {
        return QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(maxMergedFieldCount).maxFieldOccurrences(10_000_000).maxDepth(1000).build();
    }

    private static String costOfVariables(Random random, ParserOptions options) {
        // the other schemas make up their data, but here the number of objects matters
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { ts: [T]  s(v: String): String } type T { s(v: String): String }"),
                RuntimeWiring.newRuntimeWiring().build());
        int count = 5 + random.nextInt(6);
        String name = "v".repeat(random.nextInt(4) == 0 ? 1 : 50_000 + random.nextInt(50_000));
        Map<String, Object> variables = new HashMap<>();
        for (int i = 0; i < count; i++) {
            variables.put(name + i, "s" + i);
        }
        String query = "query(" + repeat(count, i -> "$" + name + i + ": String ") + ") { " + repeat(count - 1, i -> "x" + i + ": s(v: $" + name + i + ") ") + "ts { s(v: $" + name + (count - 1) + ") } }";
        ExecutionInput input = ExecutionInput.newExecutionInput().query(query).variables(variables).root(Map.of("ts", Collections.nCopies(random.nextInt(20_000), Map.of())))
                .graphQLContext(context -> context.of(ParserOptions.class, options)).build();
        GraphQL graphQL = GraphQL.newGraphQL(schema).build();
        long start = cpuTime();
        ExecutionResult result = graphQL.execute(input);
        long time = cpuTime() - start;
        return time + " " + allowance(query) + "\nkind variables\n" + result.toSpecification();
    }

    /**
     * Names of every kind that are long, also those the schema defines, in fragments that are met in many places or executed for
     * many objects.
     */
    private static String costOfLongNames(Random random, ParserOptions options) {
        IntFunction<String> pad = percent -> random.nextInt(100) < percent ? "x".repeat(2_000 + random.nextInt(40_000)) : "";
        String object = pad.apply(50) + "T";
        String abstractType = pad.apply(50) + "I";
        String field = pad.apply(50) + "f";
        String argument = pad.apply(50) + "a";
        String input = pad.apply(50) + "In";
        String inputField = pad.apply(50) + "i";
        String enumValue = pad.apply(50) + "E";
        String directive = pad.apply(50) + "d";
        String variable = pad.apply(50) + "v";
        String fragment = pad.apply(50) + "F";
        String alias = pad.apply(50) + "k";
        String fields = "{ t: " + object + "  i: " + abstractType + "  n: Int  " + field + "(" + argument + "0: " + input + "  " + argument + "1: Int): Int } ";
        String sdl = "type Query { t: " + object + "  ts: [" + object + "] } type " + object + " implements " + abstractType + " " + fields + "interface " + abstractType + " " + fields
                + "enum E { " + enumValue + "0 " + enumValue + "1 } input " + input + " { " + inputField + "0: E  " + inputField + "1: Int } "
                + "directive @" + directive + "(" + argument + ": Int) on FIELD | INLINE_FRAGMENT | FRAGMENT_SPREAD";
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl),
                RuntimeWiring.newRuntimeWiring().type(abstractType, builder -> builder.typeResolver(environment -> environment.getSchema().getObjectType(object))).build());
        schema = random.nextInt(4) == 0 ? withSlowVisibility(schema) : schema;

        String used = " @" + directive + "(" + argument + ": $" + variable + "0)";
        IntFunction<String> call = i -> alias + (random.nextInt(8) == 0 ? "" : i % 2) + ": " + field + "(" + argument + "0: {" + inputField + "0: " + enumValue + random.nextInt(2) / (1 + i) + " "
                + inputField + "1: $" + variable + "1} " + argument + "1: $" + variable + "0)" + (random.nextBoolean() ? used : "") + " ";
        int fragments = 1 + random.nextInt(4);
        String condition = random.nextInt(3) == 0 ? "" : " on " + (random.nextBoolean() ? object : abstractType);
        String nested = repeat(1 + random.nextInt(3), i -> "..." + condition + (random.nextBoolean() ? used : "") + " { " + call.apply(i) + "} ");
        boolean deep = random.nextBoolean();
        String definitions = repeat(fragments, i -> " fragment " + fragment + i + " on " + (random.nextBoolean() ? object : abstractType) + " { "
                + (deep ? "t { " : "") + nested + (i + 1 < fragments ? "..." + fragment + (i + 1) + " " : "n ") + (deep ? "} " : "") + "}");
        List<String> spreads = IntStream.range(0, fragments).mapToObj(i -> "..." + fragment + i + " ").collect(Collectors.toCollection(ArrayList::new));
        boolean execute = random.nextBoolean();
        String everywhere = "fragment S on " + object + " { " + String.join("", spreads) + "t { ..." + fragment + "0 } }";
        String query = "query($" + variable + "0: Int $" + variable + "1: Int) { " + (execute ? "ts { ...S } " : repeat(1 + random.nextInt(1_500), i -> "p" + i + ": t { ...S n } "))
                + "} " + everywhere + definitions;
        Map<String, Object> object1 = Map.of("t", Map.of());
        ExecutionInput executionInput = ExecutionInput.newExecutionInput().query(query).variables(Map.of(variable + "0", 1, variable + "1", 2))
                .root(Map.of("t", object1, "ts", Collections.nCopies(execute ? random.nextInt(3_000) : 0, object1)))
                .graphQLContext(context -> context.of(ParserOptions.class, options)).build();
        GraphQL graphQL = GraphQL.newGraphQL(schema).build();
        long start = cpuTime();
        ExecutionResult result = graphQL.execute(executionInput);
        long time = cpuTime() - start;
        String outcome = result.toSpecification().toString();
        return time + " " + allowance(query) + "\nkind long names" + (result.getErrors().isEmpty() ? " valid" : " errors") + "\n" + outcome.length() + " " + outcome.hashCode() + "\n"
                + shortened(result.getErrors().toString()) + "\n" + shortened(query);
    }

    private static String shortened(String text) {
        return text.length() > 3_000 ? text.substring(0, 3_000) + "..." : text;
    }

    private static final String COST_SDL = "type Query { t: T  u: U  ts: [T]  i: I } union U = " + repeat(8, i -> "| U" + i + " ") + repeat(8, i -> "type U" + i + " { t: T } ")
            + "type T { t: T  n: Int  g: Int  f(l: [Int], o: In): Int } input In { a: In  l: [Int] } "
            + "interface I { i: I  s: String  n: Int } " + repeat(80, i -> "type O" + i + " implements I { i: I  s: String  n: Int } ");

    /**
     * Fields with few response names whose names or arguments are long.
     */
    private static String costlyFields(Random random) {
        int size = 1 + random.nextInt(random.nextBoolean() ? 20 : 8_000);
        String pad = "x".repeat(random.nextInt(60_000));
        // these have the same hash code
        IntFunction<String> colliding = i -> pad.substring(pad.length() / 2) + ((i & 1) == 0 ? "Aa" : "BB") + ((i & 2) == 0 ? "Aa" : "BB") + ((i & 4) == 0 ? "Aa" : "BB") + ((i & 8) == 0 ? "Aa" : "BB");
        String last = random.nextInt(4) == 0 ? "2" : "1";
        return switch (random.nextInt(7)) {
            case 0 -> "k: f(" + repeat(size, i -> "a" + i + ": 1 ") + ") k: f(" + repeat(size, i -> "a" + i + ": " + (i == size - 1 ? last : "1") + " ") + ") ";
            case 1 -> "k: f(" + repeat(size, i -> "a" + i + ": 1 ") + ") k: f(" + repeat(size, i -> "a" + (size - 1 - i) + ": 1 ") + ") ";
            case 2 -> "k: f(l: [" + "1 ".repeat(size) + "]) k: f(l: [" + "1 ".repeat(size) + "]) ";
            case 3 -> repeat(1 + random.nextInt(12), i -> pad + i + ": n ");
            case 4 -> repeat(1 + random.nextInt(12), i -> colliding.apply(i) + ": n ");
            case 5 -> "k: f(" + repeat(1 + random.nextInt(8), i -> pad + i + ": 1 ") + ") k: f(" + repeat(1 + random.nextInt(8), i -> pad + i + ": 1 ") + ") ";
            default -> "k: " + pad + "y k: " + pad + "y ";
        };
    }

    /**
     * Each path of the names a and b reaches another set of fragments, and each set selects the given fields.
     */
    private static String automaton(int levels, String fields) {
        StringBuilder query = new StringBuilder("{ t { ...S0x0 } }");
        for (int d = 0; d < levels; d++) {
            for (int i = 0; i <= d; i++) {
                String common = i == 0 ? "...X " : "";
                query.append(" fragment S").append(i).append('x').append(d).append(" on T { ").append(common);
                if (d == levels - 1) {
                    query.append("e: g }");
                    continue;
                }
                String next = "...S" + (i == 0 ? 0 : i + 1) + "x" + (d + 1);
                query.append("a: t { ").append(next).append(i == 0 ? " ...S1x" + (d + 1) : "").append(" } b: t { ").append(next).append(" } }");
            }
        }
        return query + " fragment X on T { " + fields + "}";
    }

    /**
     * On each object type few sets of fragments can be reached, but many on all of them together. That work is wasted if
     * a later field exceeds a limit.
     */
    private static String unionOfAutomatons(Random random) {
        int types = 2 + random.nextInt(7);
        int levels = types + random.nextInt(4);
        StringBuilder query = new StringBuilder("{ u { ").append(repeat(types, i -> "... on U" + i + " { r: t { ...J" + i + "q0x0 } } ")).append('}');
        boolean exceeds = random.nextInt(3) > 0;
        query.append(exceeds ? " y: t { ...D0 } }" : " }");
        for (int type = 0; type < types; type++) {
            for (int d = 0; d <= levels; d++) {
                for (int q = 0; q <= (d > type ? 1 : 0); q++) {
                    query.append(" fragment J").append(type).append('q').append(q).append('x').append(d).append(" on T { ...L ");
                    for (int c = 0; c < 2 && d < levels; c++) {
                        query.append(c == 0 ? "a" : "b").append(": t { ...J").append(type).append('q').append(d == type ? c : q).append('x').append(d + 1).append(" } ");
                    }
                    query.append('}');
                }
            }
        }
        query.append(" fragment L on T { ").append("z: n ".repeat(1 + random.nextInt(2_000))).append('}');
        for (int d = 0; d < 20 && exceeds; d++) {
            query.append(" fragment D").append(d).append(" on T { ").append(d == 19 ? "n }" : "a: t { ...D" + (d + 1) + " } b: t { ...D" + (d + 1) + " } }");
        }
        return query.toString();
    }

    /**
     * The fields on the object type are merged first, although they come last. They exceed the limit at once.
     */
    private static String objectTypeLast(Random random) {
        int levels = 4 + random.nextInt(10);
        String onInterface = "x: i { e: i { ...S0x0 } } ";
        String onObjectType = "... on O0 { x: i { y: i { ...D0 } } } ";
        return "{ i { " + (random.nextInt(4) > 0 ? onInterface + onObjectType : onObjectType + onInterface) + "} }" + doubling("D", 8 + random.nextInt(13))
                + automatonOnI(levels, 0) + leavesOnI(random, levels);
    }

    /**
     * What is counted for the level and for the first object type together exceeds the limit, before the expensive second one.
     */
    private static String exceededByTheFirstObjectType(Random random) {
        int length = 11 + random.nextInt(7);
        int levels = 4 + random.nextInt(10);
        return "{ i { y: i { ...D0 } ... on O0 { x: i { ...K0 } } ... on O1 { " + (random.nextInt(4) > 0 ? "x" : "w") + ": i { ...S0x0 } } } }"
                + doubling("D", length) + doubling("K", length) + automatonOnI(levels, 0) + leavesOnI(random, levels);
    }

    /**
     * A group whose object types need nothing but the same shape is met first where not even its shape matters yet.
     */
    private static String metAgainOutsideObjectTypes(Random random) {
        int levels = 3 + random.nextInt(9);
        String first = random.nextInt(4) > 0 ? "... on O0 { x: i { ...G } } ... on O1 { x: i { s } } " : "";
        StringBuilder query = new StringBuilder("{ i { ").append(first).append("q: i { ...G } y: i { ...D0 } } } fragment G on I { ");
        query.append(repeat(levels, type -> "... on O" + type + " { r: i { ...J" + type + "q0x0 } } ")).append('}');
        for (int type = 0; type < levels; type++) {
            for (int d = 0; d <= levels; d++) {
                for (int q = 0; q <= (d > type ? 1 : 0); q++) {
                    query.append(" fragment J").append(type).append('q').append(q).append('x').append(d).append(" on I { ...X ");
                    for (int c = 0; c < 2 && d < levels; c++) {
                        query.append(c == 0 ? "a" : "b").append(": i { ...J").append(type).append('q').append(d == type ? c : q).append('x').append(d + 1).append(" } ");
                    }
                    query.append('}');
                }
            }
        }
        return query + leavesOnI(random, levels) + doubling("D", 12 + random.nextInt(9));
    }

    private static String manyObjectTypes(Random random) {
        int types = 2 + random.nextInt(79);
        String selection = List.of("x: i { s } ", "x: s ", "x: i { ...X } ", "x: i { i { s } } ").get(random.nextInt(4));
        return "{ " + repeat(1 + random.nextInt(300), i -> "p" + i + ": i { s ...F } ") + "} fragment F on I { "
                + repeat(1 + random.nextInt(1000), i -> "... on O" + i % types + " { " + selection + "} ") + "}" + leavesOnI(random, 9);
    }

    private static String automatonOnObjectTypes(Random random) {
        int levels = 3 + random.nextInt(9);
        int types = List.of(1, 2, 8, 62, 80).get(random.nextInt(5));
        return "{ i { " + repeat(types, i -> "... on O" + i + " { r: i { ...S0x0 " + (i == 1 ? "n " : "") + "} } ") + repeat(random.nextInt(30), i -> "q" + i + ": i { ...S0x0 } ") + "} }"
                + automatonOnI(levels, random.nextInt(3)) + leavesOnI(random, levels);
    }

    /**
     * The same fragments next to each other in another order, with few response names in each.
     */
    private static String spreadsInAnyOrder(Random random) {
        int fragments = 1 + random.nextInt(8);
        int size = 1 + random.nextInt(random.nextBoolean() ? 2_000 : 20);
        List<String> spreads = IntStream.range(0, fragments).mapToObj(i -> "...G" + i + " ").collect(Collectors.toCollection(ArrayList::new));
        String fields = random.nextBoolean() ? "i { s } " : "";
        return "{ " + repeat(1 + random.nextInt(600), i -> {
            Collections.shuffle(spreads, random);
            return "p" + i + ": i { z" + i + ": s " + String.join("", spreads) + "} ";
        }) + "} " + repeat(fragments, i -> "fragment G" + i + " on I { " + fields + "s ".repeat(size) + "n ".repeat(size) + "} ");
    }

    /**
     * Spreads of fragments with long names in fragments that are used everywhere. The names can have the same hash code or be
     * undefined.
     */
    private static String longFragmentNames(Random random) {
        String pad = "N".repeat(random.nextInt(4) == 0 ? 1 : 400_000);
        int fragments = 1 + random.nextInt(2);
        boolean colliding = random.nextBoolean();
        IntFunction<String> name = i -> pad + (colliding ? (i == 0 ? "Aa" : "BB") : "x" + i);
        String sibling = random.nextBoolean() ? "n " : "";
        String spreads = switch (random.nextInt(3)) {
            case 0 -> repeat(fragments, i -> "r" + i + ": t { ..." + name.apply(i) + " " + sibling + "} ");
            case 1 -> "t { " + repeat(fragments, i -> "..." + name.apply(i) + " ") + sibling + "} ";
            default -> repeat(fragments, i -> "..." + name.apply(i) + " ");
        };
        boolean undefined = random.nextInt(8) == 0;
        return "{ " + repeat(1 + random.nextInt(3_000), i -> "p" + i + ": t { ...S n } ") + "} fragment S on T { " + spreads + "} "
                + repeat(undefined ? 0 : fragments, i -> "fragment " + name.apply(i) + " on T { n } ");
    }

    /**
     * Like {@link #spreadsInAnyOrder} with fields that go deeper, so that there is more to visit for each order.
     */
    private static String nestedSpreadsInAnyOrder(Random random) {
        int fragments = 2 + random.nextInt(7);
        int levels = 1 + random.nextInt(7);
        List<String> spreads = IntStream.range(0, fragments).mapToObj(i -> "...G" + i + " ").collect(Collectors.toCollection(ArrayList::new));
        return "{ " + repeat(1 + random.nextInt(600), i -> {
            Collections.shuffle(spreads, random);
            return "p" + i + ": t { " + String.join("", spreads) + "} ";
        }) + "} " + repeat(fragments, i -> "fragment G" + i + " on T { " + "n t { ".repeat(levels) + "n " + "} ".repeat(levels) + "} ");
    }

    /**
     * A field visibility is code of the application, and may take far longer than anything else that is done for a field.
     */
    private static GraphQLSchema withSlowVisibility(GraphQLSchema schema) {
        BlockedFields.Builder blocked = BlockedFields.newBlock();
        IntStream.range(0, 30).forEach(i -> blocked.addPattern("Type" + i + "[.](secret|internal).*"));
        GraphQLCodeRegistry registry = schema.getCodeRegistry().transform(builder -> builder.fieldVisibility(blocked.build()));
        return schema.transform(builder -> builder.codeRegistry(registry));
    }

    /**
     * Fragments on I that expand to twice as many fields with each one.
     */
    private static String doubling(String name, int length) {
        return repeat(length, i -> " fragment " + name + i + " on I { " + (i == length - 1 ? "s" : "a: i { ..." + name + (i + 1) + " } b: i { ..." + name + (i + 1) + " }") + " }");
    }

    /**
     * Like {@link #automaton} without the first field. The fields can be on several object types.
     */
    private static String automatonOnI(int levels, int types) {
        StringBuilder query = new StringBuilder();
        for (int d = 0; d < levels; d++) {
            for (int i = 0; i <= d; i++) {
                query.append(" fragment S").append(i).append('x').append(d).append(" on I { ").append(i == 0 ? "...X " : "");
                String next = "...S" + (i == 0 ? 0 : i + 1) + "x" + (d + 1);
                String fields = d == levels - 1 ? "s " : "a: i { " + next + (i == 0 ? " ...S1x" + (d + 1) : "") + " } b: i { " + next + " } ";
                query.append(types == 0 ? fields : repeat(types, type -> "... on O" + type + " { " + fields + "} ")).append('}');
            }
        }
        return query.toString();
    }

    /**
     * Fewer if there are many sets of fragments that have them.
     */
    private static String leavesOnI(Random random, int levels) {
        int count = 1 + random.nextInt(Math.min(random.nextBoolean() ? 100 : 8_000, 1_000_000 >> levels));
        return " fragment X on I { " + "s ".repeat(count) + "}";
    }

    private static String repeat(int count, IntFunction<String> text) {
        return IntStream.range(0, count).mapToObj(text).collect(Collectors.joining());
    }

    private static long cpuTime() {
        return ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
    }

    static String coercion(String text, int round, long seed) {
        Random random = random(seed, round);
        GraphQLSchema schema = schema(text, seed);
        if (schema == null) {
            return "no schema";
        }
        Generator generator = new Generator(schema, random, random.nextInt(3) > 0 ? 0 : 1 + random.nextInt(3), false);
        generator.inputHeavy = true;
        String query = generator.document();
        Map<String, Object> variables = generator.variableValues();
        String shown = query + "\n" + render(variables);
        Predicate<OperationValidationRule> none = rule -> false;
        boolean unvalidated = random.nextInt(10) == 0;
        ExecutionInput input = ExecutionInput.newExecutionInput().query(query).variables(variables).operationName(generator.operationName())
                .locale(LOCALES[random.nextInt(LOCALES.length)])
                .graphQLContext(context -> {
                    if (unvalidated) {
                        context.of(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT, none);
                    }
                    if (random.nextInt(8) == 0) {
                        context.of(InputInterceptor.class, INTERCEPTOR);
                    }
                    if (random.nextInt(8) == 0) {
                        context.of(InputValueLimits.KEY, InputValueLimits.newInputValueLimits().maxDepth(1 + random.nextInt(4)).build());
                    }
                }).build();
        LOG.get().setLength(0);
        String outcome;
        try {
            ExecutionResult result = GraphQL.newGraphQL(schema).build().execute(input);
            outcome = (result.getErrors().isEmpty() ? "ok" : result.isDataPresent() ? "partial" : "failed") + "\n" + result.getErrors().stream().map(ValidateDriver::error).toList() + "\n" + result.getData();
        } catch (Throwable e) {
            if (e instanceof StackOverflowError || e.getCause() instanceof StackOverflowError) {
                // a cycle of fragments that was not validated: how far it gets depends on the size of the Java frames
                return "overflow\n" + shown;
            }
            outcome = "threw " + e.getClass().getName() + " " + stable(String.valueOf(e.getMessage()));
        }
        int line = outcome.indexOf('\n') < 0 ? outcome.length() : outcome.indexOf('\n');
        return outcome.substring(0, line) + "\n" + shown + stable(outcome.substring(line)) + "\n" + LOG.get();
    }

    private static String stable(String outcome) {
        // class cast messages name the class loader
        return outcome.replaceAll("Loader @[0-9a-f]+", "Loader");
    }

    private static Random random(long seed, int round) {
        return new Random(seed * 7_919 + round * 104_729L);
    }

    private static Document parse(String query, Random random) {
        boolean locations = random.nextInt(8) != 0;
        ParserOptions options = ParserOptions.getDefaultOperationParserOptions().transform(builder -> builder.captureSourceLocation(locations).maxTokens(1_000_000));
        return Parser.parse(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build());
    }

    /**
     * A document built by hand may use one node instance in several places, which text never produces.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Document shareNodes(Document document, Random random) {
        List<Definition> definitions = new ArrayList<>(document.getDefinitions());
        int at = definitions.indexOf(document.getDefinitionsOfType(OperationDefinition.class).get(0));
        SelectionSet shared = ((OperationDefinition) definitions.get(at)).getSelectionSet();
        Selection first = shared.getSelections().get(0);
        List<Selection> repeated = new ArrayList<>(shared.getSelections());
        repeated.addAll(shared.getSelections());
        repeated.add(Field.newField("wrap").alias("w").selectionSet(shared).build());
        if (first instanceof Field && ((Field) first).getSelectionSet() != null) {
            repeated.add(((Field) first).transform(builder -> builder.alias("other")));
            repeated.add(((Field) first).transform(builder -> builder.directives(List.of())));
        }
        SelectionSet selections = SelectionSet.newSelectionSet().selections(repeated).build();
        definitions.set(at, ((OperationDefinition) definitions.get(at)).transform(builder -> builder.selectionSet(selections)));
        definitions.add(((OperationDefinition) definitions.get(at)).transform(builder -> builder.name("Shared")));
        if (random.nextBoolean()) {
            // the same nodes below another type
            definitions.add(random.nextInt(definitions.size() + 1), ((OperationDefinition) definitions.get(at))
                    .transform(builder -> builder.name("Mutation").operation(OperationDefinition.Operation.MUTATION).selectionSet(random.nextBoolean() ? shared : selections)));
        }
        if (random.nextBoolean()) {
            definitions.add(definitions.get(at));
        }
        return document.transform(builder -> builder.definitions(definitions));
    }

    private static QueryComplexityLimits limits(Random random) {
        return switch (random.nextInt(8)) {
            case 0 -> QueryComplexityLimits.NONE;
            case 1 -> QueryComplexityLimits.newLimitsWithDefaults().maxDepth(1 + random.nextInt(6)).build();
            case 2 -> QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(1 + random.nextInt(20)).build();
            case 3 -> QueryComplexityLimits.newLimitsWithDefaults().maxFieldOccurrences(1 + random.nextInt(25)).build();
            case 4 -> QueryComplexityLimits.NONE.transform(builder -> builder.introspectionLimitsEnabled(true)
                    .maxIntrospectionDepth(1 + random.nextInt(8)).maxIntrospectionMergedFieldCount(1 + random.nextInt(20)));
            case 5 -> QueryComplexityLimits.newLimitsWithDefaults().introspectionLimitsEnabled(false).build();
            default -> null;
        };
    }

    private static Predicate<OperationValidationRule> rules(Random random) {
        if (random.nextInt(3) > 0) {
            return rule -> true;
        }
        int bits = random.nextInt() | (random.nextBoolean() ? random.nextInt() : 0);
        return rule -> (bits >> (rule.ordinal() % 32) & 1) == 1;
    }

    private static String errors(List<ValidationError> errors) {
        StringBuilder out = new StringBuilder();
        for (ValidationError error : errors) {
            out.append(error.getValidationErrorType()).append('|').append(error.getQueryPath()).append('|').append(error(error)).append('\n');
        }
        return out.toString();
    }

    private static String error(GraphQLError error) {
        return error.getClass().getSimpleName() + "|" + error.getErrorType() + "|" + error.getMessage() + "|" + (error.getLocations() == null ? null
                : error.getLocations().stream().map(Driver::location).toList()) + "|" + error.getPath() + "|" + error.getExtensions();
    }

    // --- schemas ---

    private static GraphQLSchema schema(String text, long seed) {
        String sdl = seed % 3 == 0 ? RICH_SDL : text;
        if (!sdl.contains("Query")) {
            return null;
        }
        Object[] last = LAST_SCHEMA.get();
        if (last != null && last[0].equals(sdl) && last[1].equals(seed)) {
            return (GraphQLSchema) last[2];
        }
        GraphQLSchema schema = build(sdl, seed);
        LAST_SCHEMA.set(new Object[]{sdl, seed, schema});
        return schema;
    }

    private static GraphQLSchema build(String sdl, long seed) {
        try {
            TypeDefinitionRegistry registry = new SchemaParser().parse(sdl);
            GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.newRuntimeWiring().wiringFactory(new Wiring()).build());
            if (sdl == RICH_SDL) {
                schema = withProgrammaticDefaults(schema);
            }
            if (seed % 5 == 1) {
                GraphQLCodeRegistry hiding = schema.getCodeRegistry().transform(builder -> builder.fieldVisibility(new Hiding(seed)));
                schema = schema.transform(builder -> builder.codeRegistry(hiding));
            }
            return schema;
        } catch (Exception | StackOverflowError | AssertionError e) {
            return null;
        }
    }

    /**
     * SDL defaults are literals. The programmatic API also has external and already coerced ("internal") ones.
     */
    @SuppressWarnings("deprecation")
    private static GraphQLSchema withProgrammaticDefaults(GraphQLSchema schema) {
        GraphQLInputObjectType deep = (GraphQLInputObjectType) schema.getType("Deep");
        GraphQLScalarType any = (GraphQLScalarType) schema.getType("Any");
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("n", 4);
        value.put("anys", List.of("p", 2));
        GraphQLFieldDefinition field = GraphQLFieldDefinition.newFieldDefinition().name("programmatic").type(Scalars.GraphQLInt)
                .argument(argument("external", any).defaultValueProgrammatic("ext"))
                .argument(argument("externalObject", deep).defaultValueProgrammatic(value))
                .argument(argument("externalNonNull", GraphQLNonNull.nonNull(Scalars.GraphQLInt)).defaultValueProgrammatic(7))
                .argument(argument("internal", any).defaultValue("int"))
                .argument(argument("internalList", GraphQLList.list(any)).defaultValue(new ArrayList<>(List.of("a", "b"))))
                .argument(argument("nullDefault", any).defaultValueProgrammatic(null))
                .argument(argument("plain", GraphQLList.list(GraphQLNonNull.nonNull(deep))))
                .build();
        DataFetcher<?> fetcher = ValidateDriver::fetch;
        GraphQLObjectType query = schema.getQueryType().transform(builder -> builder.field(field));
        GraphQLCodeRegistry registry = schema.getCodeRegistry().transform(builder -> builder.dataFetcher(graphql.schema.FieldCoordinates.coordinates("Query", "programmatic"), fetcher));
        return GraphQLSchema.newSchema(schema).query(query).codeRegistry(registry).build();
    }

    private static GraphQLArgument.Builder argument(String name, graphql.schema.GraphQLInputType type) {
        return GraphQLArgument.newArgument().name(name).type(type);
    }

    record Hiding(long seed) implements GraphqlFieldVisibility {
        private boolean hidden(String container, String field) {
            return !container.startsWith("__") && ((container + field).hashCode() * 31L + seed) % 5 == 0;
        }

        @Override
        public List<GraphQLFieldDefinition> getFieldDefinitions(GraphQLFieldsContainer container) {
            return container.getFieldDefinitions().stream().filter(field -> !hidden(container.getName(), field.getName())).toList();
        }

        @Override
        public GraphQLFieldDefinition getFieldDefinition(GraphQLFieldsContainer container, String name) {
            return hidden(container.getName(), name) ? null : container.getFieldDefinition(name);
        }

        @Override
        public List<GraphQLInputObjectField> getFieldDefinitions(GraphQLInputFieldsContainer container) {
            return container.getFieldDefinitions().stream().filter(field -> !hidden(container.getName(), field.getName())).toList();
        }

        @Override
        public GraphQLInputObjectField getFieldDefinition(GraphQLInputFieldsContainer container, String name) {
            return hidden(container.getName(), name) ? null : container.getFieldDefinition(name);
        }
    }

    static class Wiring implements WiringFactory {
        @Override
        public boolean providesScalar(ScalarWiringEnvironment environment) {
            return !ScalarInfo.isGraphqlSpecifiedScalar(environment.getScalarTypeDefinition().getName());
        }

        @Override
        public GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
            String name = environment.getScalarTypeDefinition().getName();
            return GraphQLScalarType.newScalar().name(name).coercing(new LoggingCoercing(name)).build();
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

        private static TypeResolver resolver(String name) {
            return environment -> {
                GraphQLType type = environment.getSchema().getType(name);
                List<? extends GraphQLNamedType> members = type instanceof GraphQLInterfaceType ? environment.getSchema().getImplementations((GraphQLInterfaceType) type)
                        : ((GraphQLUnionType) type).getTypes();
                return members.isEmpty() ? null : (GraphQLObjectType) members.get(Math.floorMod(environment.getField().getResultKey().hashCode(), members.size()));
            };
        }

        @Override
        public boolean providesDataFetcher(FieldWiringEnvironment environment) {
            return true;
        }

        @Override
        public DataFetcher<?> getDataFetcher(FieldWiringEnvironment environment) {
            return ValidateDriver::fetch;
        }
    }

    private static Object fetch(DataFetchingEnvironment environment) {
        LOG.get().append("fetch ").append(environment.getExecutionStepInfo().getPath()).append(' ').append(render(environment.getArguments())).append('\n');
        return value(environment.getFieldType(), environment.getField().getResultKey().hashCode());
    }

    private static Object value(GraphQLOutputType type, int salt) {
        GraphQLType nullable = GraphQLTypeUtil.unwrapNonNull(type);
        if (nullable instanceof GraphQLList) {
            return Arrays.asList(value((GraphQLOutputType) ((GraphQLList) nullable).getWrappedType(), salt), value((GraphQLOutputType) ((GraphQLList) nullable).getWrappedType(), salt));
        }
        if (nullable instanceof GraphQLEnumType) {
            return ((GraphQLEnumType) nullable).getValues().get(0).getValue();
        }
        return nullable instanceof GraphQLScalarType ? (Object) 1 : "object";
    }

    static class LoggingCoercing implements Coercing<Object, Object> {
        private final String name;

        LoggingCoercing(String name) {
            this.name = name;
        }

        @Override
        public Object serialize(Object result, GraphQLContext context, Locale locale) {
            return name + result;
        }

        @Override
        public Object parseValue(Object input, GraphQLContext context, Locale locale) {
            LOG.get().append("parseValue ").append(name).append(' ').append(render(input)).append(' ').append(locale).append('\n');
            return convert(String.valueOf(input), input, CoercingParseValueException::new);
        }

        @Override
        public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
            String text = AstPrinter.printAstCompact(input);
            LOG.get().append("parseLiteral ").append(name).append(' ').append(text).append(' ').append(render(variables.toMap())).append(' ').append(locale).append('\n');
            return convert(text, text, message -> CoercingParseLiteralException.newCoercingParseLiteralException().message(message).extensions(Map.of("scalar", name)).build());
        }

        @Override
        public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
            LOG.get().append("valueToLiteral ").append(name).append(' ').append(render(input)).append('\n');
            return input instanceof Integer ? IntValue.of((Integer) input) : StringValue.of(String.valueOf(input));
        }

        private Object convert(String text, Object value, java.util.function.Function<String, RuntimeException> failure) {
            if (text.contains("bad")) {
                throw failure.apply(text.contains("bad0") ? null : name + " rejects " + text);
            }
            if (text.contains("boom")) {
                throw new IllegalStateException("scalar " + name + " broke");
            }
            return text.contains("nil") ? null : value;
        }
    }

    /**
     * Renders a coerced value with its Java types and whether its containers can be modified, both visible to fetchers.
     */
    @SuppressWarnings("unchecked")
    static String render(Object value) {
        if (value instanceof Map) {
            StringBuilder out = new StringBuilder(modifiable((Map<Object, Object>) value) ? "M{" : "{");
            ((Map<?, ?>) value).forEach((key, element) -> out.append(key).append(':').append(render(element)).append(','));
            return out.append('}').toString();
        }
        if (value instanceof Collection) {
            StringBuilder out = new StringBuilder(modifiable((Collection<Object>) value) ? "M[" : "[");
            ((Collection<?>) value).forEach(element -> out.append(render(element)).append(','));
            return out.append(']').toString();
        }
        if (value instanceof Object[]) {
            return "array" + render(Arrays.asList((Object[]) value));
        }
        return value == null ? "null" : value.getClass().getSimpleName() + ":" + (value instanceof graphql.language.Node ? AstPrinter.printAstCompact((graphql.language.Node<?>) value) : value);
    }

    private static boolean modifiable(Map<Object, Object> map) {
        try {
            map.put("~", 1);
            map.remove("~");
            return true;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    private static boolean modifiable(Collection<Object> collection) {
        Object marker = new Object();
        try {
            collection.add(marker);
            collection.remove(marker);
            return true;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    // --- random walk ---

    static class Generator {
        private static final String[] ALIASES = {"a", "b", "c", "x", "same", "name"};
        private final GraphQLSchema schema;
        private final Random random;
        /**
         * Percentage of decisions that go wrong on purpose.
         */
        private final int mistakes;
        private final boolean wide;
        boolean inputHeavy;
        private final List<GraphQLCompositeType> composites = new ArrayList<>();
        private final Map<String, String> variableTypes = new LinkedHashMap<>();
        private final Map<String, GraphQLType> variableGraphQLTypes = new LinkedHashMap<>();
        private Set<String> used = new TreeSet<>();
        private Set<String> spreads = new TreeSet<>();
        private final Map<String, Set<String>> usedByFragment = new LinkedHashMap<>();
        private final Map<String, Set<String>> spreadsByFragment = new LinkedHashMap<>();
        private List<String> fragmentNames = new ArrayList<>();
        private final List<GraphQLCompositeType> fragmentTypes = new ArrayList<>();
        private int currentFragment = -1;
        private int budget = 60;
        private final List<String> operations = new ArrayList<>();

        Generator(GraphQLSchema schema, Random random, int mistakes, boolean wide) {
            this.schema = schema;
            this.random = random;
            this.mistakes = mistakes;
            this.wide = wide;
            for (GraphQLNamedType type : schema.getAllTypesAsList()) {
                if (type instanceof GraphQLCompositeType && !type.getName().startsWith("__")) {
                    composites.add((GraphQLCompositeType) type);
                }
            }
        }

        private boolean mistake() {
            return random.nextInt(100) < mistakes;
        }

        private boolean chance(int percent) {
            return random.nextInt(100) < percent;
        }

        private <T> T pick(List<T> list) {
            return list.get(random.nextInt(list.size()));
        }

        String operationName() {
            return operations.isEmpty() ? null : operations.get(0);
        }

        String document() {
            int fragments = chance(50) ? 0 : 1 + random.nextInt(5);
            for (int i = 0; i < fragments; i++) {
                fragmentNames.add("F" + (mistake() && i > 0 ? i - 1 : i));
                fragmentTypes.add(pick(composites));
            }
            List<String> bodies = new ArrayList<>();
            for (int i = 0; i < fragments; i++) {
                currentFragment = i;
                used = new TreeSet<>();
                spreads = new TreeSet<>();
                budget = 15;
                String condition = mistake() ? pick(List.of("Missing", "String", "Int")) : fragmentTypes.get(i).getName();
                bodies.add("fragment " + fragmentNames.get(i) + " on " + condition + directives("FRAGMENT_DEFINITION") + selections(fragmentTypes.get(i), 2));
                usedByFragment.put(fragmentNames.get(i), used);
                spreadsByFragment.put(fragmentNames.get(i), spreads);
            }
            currentFragment = -1;
            int count = chance(75) ? 1 : 1 + random.nextInt(3);
            List<String> definitions = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                definitions.add(operation(i, count));
            }
            // fragments nothing uses are reported, so drop them unless this document may be wrong
            for (int i = 0; i < fragments; i++) {
                if (chance(mistakes * 2) || allSpreads.contains(fragmentNames.get(i))) {
                    definitions.add(random.nextInt(definitions.size() + 1), bodies.get(i));
                }
            }
            if (mistake()) {
                definitions.add(random.nextInt(definitions.size() + 1), pick(List.of("type Extra { a: Int }",
                        "type Extra implements Missing @unknown(a: { b: 1, b: 2 }) @skip(if: true) { f(a: [Missing!] = [{ a: 1, a: 1 }] @include(if: 1)): Missing @deprecated(nope: 1) }",
                        "input I @oneOf { a: Missing = { x: [1, { y: 1, y: 2 }] } @deprecated b: [[Int]] }", "enum E @unknown { A @deprecated B @skip(if: true) }",
                        "union U @tag = Missing | Query", "extend schema @include(if: true) { query: Missing }", "directive @d(a: Missing = 1 @tag) on FIELD", "schema { query: Q }", "directive @d on FIELD", "extend type Query { z: Int }", "scalar Z")));
            }
            return String.join("\n", definitions);
        }

        private final Set<String> allSpreads = new TreeSet<>();

        private String operation(int index, int count) {
            used = new TreeSet<>();
            spreads = new TreeSet<>();
            budget = wide && chance(20) ? 400 : 60;
            String keyword = "query";
            GraphQLObjectType root = schema.getQueryType();
            int kind = random.nextInt(10);
            if (kind == 0 && (schema.getMutationType() != null || mistake())) {
                keyword = "mutation";
                root = schema.getMutationType();
            } else if (kind == 1 && !inputHeavy && (schema.getSubscriptionType() != null || mistake())) {
                keyword = "subscription";
                root = schema.getSubscriptionType();
            }
            String name = count == 1 && chance(40) || mistake() ? null : "Op" + (mistake() ? 0 : index);
            if (index == 0 && name != null) {
                operations.add(name);
            }
            String directives = directives(keyword.toUpperCase(Locale.ROOT));
            String selections = keyword.equals("subscription") && chance(70) ? "{ " + field(root == null ? schema.getQueryType() : root, 3) + "}"
                    : selections(root == null ? schema.getQueryType() : root, wide ? 5 : 3);
            Set<String> needed = new LinkedHashSet<>(used);
            List<String> pending = new ArrayList<>(spreads);
            Set<String> seen = new TreeSet<>();
            while (!pending.isEmpty()) {
                String fragment = pending.remove(pending.size() - 1);
                if (seen.add(fragment) && usedByFragment.containsKey(fragment)) {
                    needed.addAll(usedByFragment.get(fragment));
                    pending.addAll(spreadsByFragment.get(fragment));
                }
            }
            allSpreads.addAll(seen);
            List<String> declared = new ArrayList<>();
            for (String variable : needed) {
                if (!mistake()) {
                    declared.add(declaration(variable));
                }
                if (mistake()) {
                    declared.add(declaration(variable));
                }
            }
            if (mistake()) {
                declared.add("$unused: " + pick(List.of("Int", "Missing", "[String!]!", schema.getQueryType().getName())) + (chance(30) ? " = 5" : ""));
            }
            if (declared.isEmpty() && name == null && directives.isEmpty() && keyword.equals("query") && chance(60)) {
                return selections;
            }
            return keyword + (name == null ? "" : " " + name) + (declared.isEmpty() ? "" : "(" + String.join(", ", declared) + ")") + directives + " " + selections;
        }

        private String declaration(String variable) {
            Set<String> before = used;
            used = new TreeSet<>();
            GraphQLType type = variableGraphQLTypes.get(variable);
            String text = "$" + variable + ": " + variableTypes.get(variable);
            // the grammar has no variables in default values
            allowVariables = false;
            if (type != null && chance(variableTypes.get(variable).endsWith("!") ? 8 : 25)) {
                text += " = " + literal(mistake() ? Scalars.GraphQLInt : chance(10) ? type : GraphQLTypeUtil.unwrapNonNull(type), 2, mistake());
            }
            allowVariables = true;
            text += chance(5) ? directives("VARIABLE_DEFINITION") : "";
            used = before;
            return text;
        }

        private String selections(GraphQLCompositeType type, int depth) {
            StringBuilder out = new StringBuilder("{ ");
            int count = 1 + random.nextInt(wide ? 6 : 4);
            for (int i = 0; i < count; i++) {
                int kind = random.nextInt(100);
                if (kind < 70 || depth == 0) {
                    out.append(field(type, depth));
                } else if (kind < 87) {
                    GraphQLCompositeType condition = chance(30) ? null : mistake() ? pick(composites) : related(type);
                    String name = condition == null ? "" : " on " + (mistake() ? pick(List.of("Missing", "Int", "Boolean")) : condition.getName());
                    out.append("...").append(name).append(directives("INLINE_FRAGMENT")).append(' ').append(selections(condition == null ? type : condition, depth - 1));
                } else {
                    String fragment = fragment(type);
                    out.append(fragment == null ? field(type, depth) : "..." + fragment + directives("FRAGMENT_SPREAD") + " ");
                }
            }
            return out.append("} ").toString();
        }

        private String fragment(GraphQLCompositeType type) {
            List<String> candidates = new ArrayList<>();
            for (int i = 0; i < fragmentNames.size(); i++) {
                boolean acyclic = i > currentFragment;
                if ((acyclic && overlaps(type, fragmentTypes.get(i))) || mistake()) {
                    candidates.add(fragmentNames.get(i));
                }
            }
            if (mistake()) {
                candidates.add("Nowhere");
            }
            if (candidates.isEmpty()) {
                return null;
            }
            String name = pick(candidates);
            spreads.add(name);
            return name;
        }

        private Set<String> possible(GraphQLCompositeType type) {
            Set<String> names = new TreeSet<>();
            if (type instanceof GraphQLInterfaceType) {
                schema.getImplementations((GraphQLInterfaceType) type).forEach(object -> names.add(object.getName()));
            } else if (type instanceof GraphQLUnionType) {
                ((GraphQLUnionType) type).getTypes().forEach(object -> names.add(object.getName()));
            } else {
                names.add(type.getName());
            }
            return names;
        }

        private boolean overlaps(GraphQLCompositeType left, GraphQLCompositeType right) {
            Set<String> common = possible(left);
            common.retainAll(possible(right));
            return left == right || !common.isEmpty();
        }

        private GraphQLCompositeType related(GraphQLCompositeType type) {
            List<GraphQLCompositeType> related = new ArrayList<>();
            for (GraphQLCompositeType candidate : composites) {
                if (overlaps(type, candidate)) {
                    related.add(candidate);
                }
            }
            return related.isEmpty() ? type : pick(related);
        }

        private String field(GraphQLCompositeType type, int depth) {
            budget--;
            if (mistake()) {
                return pick(List.of("missing ", "missing { x } ", "alias: missing(a: 1) ", "__schema ", "__typename { x } "));
            }
            if (chance(type instanceof GraphQLUnionType ? 100 : 6)) {
                return (chance(20) ? "t: " : "") + "__typename" + directives("FIELD") + " ";
            }
            if (type == schema.getQueryType() && chance(inputHeavy ? 1 : 6)) {
                return introspection();
            }
            List<GraphQLFieldDefinition> fields = schema.getCodeRegistry().getFieldVisibility().getFieldDefinitions((GraphQLFieldsContainer) type);
            if (fields.isEmpty()) {
                return "__typename ";
            }
            GraphQLFieldDefinition field = pick(fields);
            for (int attempt = 0; attempt < 3 && inputHeavy && field.getArguments().isEmpty(); attempt++) {
                field = pick(fields);
            }
            GraphQLType target = GraphQLTypeUtil.unwrapAll(field.getType());
            boolean leaf = !(target instanceof GraphQLCompositeType);
            if (!leaf && (depth == 0 || budget < 0)) {
                return "__typename ";
            }
            StringBuilder out = new StringBuilder(chance(mistakes == 0 ? 3 : 15) ? pick(List.of(ALIASES)) + ": " : chance(25) || inputHeavy ? "u" + random.nextInt(1_000_000) + ": " : "");
            out.append(field.getName()).append(arguments(field.getArguments())).append(directives("FIELD")).append(' ');
            if (!leaf && !mistake()) {
                out.append(selections((GraphQLCompositeType) target, depth - 1));
            } else if (leaf && mistake()) {
                out.append("{ sub } ");
            }
            return out.toString();
        }

        private String introspection() {
            return pick(List.of("__schema { types { name fields { name } } queryType { name } } ", "__type(name: \"Query\") { name fields { type { name ofType { name } } } } ",
                    "__type(name: \"A\") { fields { type { fields { name } } } } ", "s: __schema { queryType { name } } t: __schema { types { kind } } ", "__type { name } ",
                    "__schema { types { ...on __Type { interfaces { name } possibleTypes { name } inputFields { name defaultValue } } } } ", "__type(name: $undefinedName) { name } ",
                    "__schema { types { fields { name } fields { args { name } } } directives { name args { type { fields { name } } } } } "));
        }

        private String directives(String location) {
            if (!chance(inputHeavy ? 6 : 10)) {
                return "";
            }
            StringBuilder out = new StringBuilder();
            int count = 1 + (!inputHeavy && chance(20) ? 1 : 0);
            for (int i = 0; i < count; i++) {
                if (mistake()) {
                    out.append(pick(List.of(" @unknown", " @skip", " @include(if: 1)", " @include(if: true, if: false)", " @deprecated", " @skip(iff: true)")));
                    continue;
                }
                List<GraphQLDirective> valid = new ArrayList<>();
                for (GraphQLDirective directive : schema.getDirectives()) {
                    if (directive.validLocations().contains(DirectiveLocation.valueOf(location)) || mistake()) {
                        valid.add(directive);
                    }
                }
                if (!valid.isEmpty()) {
                    GraphQLDirective directive = pick(valid);
                    if (!inputHeavy || !directive.getName().equals("defer")) {
                        out.append(" @").append(directive.getName()).append(arguments(directive.getArguments()));
                    }
                }
            }
            return out.toString();
        }

        private String arguments(List<GraphQLArgument> definitions) {
            List<String> arguments = new ArrayList<>();
            for (GraphQLArgument definition : definitions) {
                boolean required = GraphQLTypeUtil.isNonNull(definition.getType()) && !definition.hasSetDefaultValue();
                if (required ? !mistake() : chance(inputHeavy ? 65 : 40)) {
                    arguments.add(definition.getName() + ": " + literal(definition.getType(), 3, false));
                }
                if (mistake()) {
                    arguments.add(definition.getName() + ": " + literal(definition.getType(), 1, true));
                }
            }
            if (mistake()) {
                arguments.add("nope: " + pick(List.of("1", "{ a: $undefined }", "[1, {b: 2}]", "$undefined", "null")));
            }
            if (chance(30)) {
                java.util.Collections.shuffle(arguments, random);
            }
            return arguments.isEmpty() ? "" : "(" + String.join(", ", arguments) + ")";
        }

        private String variable(GraphQLType type) {
            String printed = GraphQLTypeUtil.simplePrint(type);
            for (Map.Entry<String, String> entry : variableTypes.entrySet()) {
                if (entry.getValue().equals(printed) && chance(40)) {
                    used.add(entry.getKey());
                    return "$" + entry.getKey();
                }
            }
            String name = "v" + variableTypes.size();
            if (mistake()) {
                variableTypes.put(name, pick(List.of("Int", "[String]", "Missing", schema.getQueryType().getName())));
            } else {
                boolean stricter = !printed.endsWith("!") && chance(20);
                boolean looser = printed.endsWith("!") && chance(10);
                variableTypes.put(name, stricter ? printed + "!" : looser ? printed.substring(0, printed.length() - 1) : printed);
                variableGraphQLTypes.put(name, type);
            }
            used.add(name);
            return "$" + name;
        }

        private String literal(GraphQLType type, int depth, boolean wrong) {
            if (wrong || mistake()) {
                return pick(List.of("1", "\"text\"", "true", "null", "1.5", "WRONG", "{ a: 1 }", "[1, \"a\"]", "[]", "{}", "99999999999", allowVariables ? "$undefined" : "2", "{ a: 1, a: 2 }", "\"bad\"", "\"bad0\""));
            }
            boolean nonNull = GraphQLTypeUtil.isNonNull(type);
            if (depth > 0 && chance(inputHeavy ? 30 : 20) && allowVariables) {
                return variable(type);
            }
            if (!nonNull && chance(8)) {
                return "null";
            }
            GraphQLType nullable = GraphQLTypeUtil.unwrapNonNull(type);
            if (nullable instanceof GraphQLList) {
                GraphQLType element = ((GraphQLList) nullable).getWrappedType();
                if (chance(20)) {
                    return literal(element, depth - 1, false);
                }
                List<String> elements = new ArrayList<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    elements.add(literal(element, depth - 1, false));
                }
                return "[" + String.join(", ", elements) + "]";
            }
            if (nullable instanceof GraphQLInputObjectType) {
                return object((GraphQLInputObjectType) nullable, depth);
            }
            if (nullable instanceof GraphQLEnumType) {
                List<GraphQLEnumValueDefinition> values = ((GraphQLEnumType) nullable).getValues();
                return values.isEmpty() ? "NONE" : pick(values).getName();
            }
            switch (((GraphQLNamedType) nullable).getName()) {
                case "Int":
                    return Integer.toString(random.nextInt(200) - 100);
                case "Float":
                    return chance(50) ? "2" : "2.5e1";
                case "Boolean":
                    return Boolean.toString(random.nextBoolean());
                case "String":
                    return chance(20) ? "\"\"\"block\"\"\"" : "\"s" + random.nextInt(5) + "\"";
                case "ID":
                    return chance(50) ? "12" : "\"id\"";
                default:
                    return custom(depth);
            }
        }

        boolean allowVariables = true;

        private String custom(int depth) {
            List<String> values = List.of("1", "\"any\"", "true", "ENUM", "{ k: [1, 2] }", "[\"x\", null]", "\"nil\"", "3.25");
            if (chance(4)) {
                return chance(20) ? "\"boom\"" : "\"bad\"";
            }
            return depth > 0 && allowVariables && chance(10) ? "{ v: " + variable(GraphQLNonNull.nonNull(Scalars.GraphQLInt)) + " }" : pick(values);
        }

        private String object(GraphQLInputObjectType type, int depth) {
            List<String> fields = new ArrayList<>();
            List<GraphQLInputObjectField> definitions = schema.getCodeRegistry().getFieldVisibility().getFieldDefinitions(type);
            if (type.isOneOf() && !definitions.isEmpty() && !mistake()) {
                GraphQLInputObjectField field = depth > 0 ? pick(definitions) : definitions.get(0);
                return "{ " + field.getName() + ": " + literal(GraphQLNonNull.nonNull(GraphQLTypeUtil.unwrapNonNull(field.getType())), depth - 1, false) + " }";
            }
            for (GraphQLInputObjectField field : definitions) {
                boolean required = GraphQLTypeUtil.isNonNull(field.getType()) && !field.hasSetDefaultValue();
                if (required ? depth > -4 && !mistake() : depth > 0 && chance(30)) {
                    fields.add(field.getName() + ": " + literal(field.getType(), depth - 1, false));
                }
                if (mistake()) {
                    fields.add(field.getName() + ": 1");
                }
            }
            if (mistake()) {
                fields.add("nope: 1");
            }
            return "{ " + String.join(", ", fields) + " }";
        }

        // --- raw variable values ---

        Map<String, Object> variableValues() {
            Map<String, Object> values = new LinkedHashMap<>();
            variableTypes.forEach((name, printed) -> {
                if (chance(printed.endsWith("!") ? 97 : 80)) {
                    values.put(name, external(variableGraphQLTypes.get(name), 3, printed.endsWith("!") && !chance(2)));
                }
            });
            if (chance(10)) {
                values.put("undeclared", 1);
            }
            return values;
        }

        private Object external(GraphQLType type, int depth, boolean required) {
            if (type == null || chance(2)) {
                return pick(Arrays.asList(1, "text", true, 1.5, List.of(1), Map.of("a", 1), 99999999999L, new BigInteger("77"), null, "bad", "boom"));
            }
            if (!required && !GraphQLTypeUtil.isNonNull(type) && chance(12)) {
                return null;
            }
            GraphQLType nullable = GraphQLTypeUtil.unwrapNonNull(type);
            if (nullable instanceof GraphQLList) {
                GraphQLType element = ((GraphQLList) nullable).getWrappedType();
                if (chance(20)) {
                    return external(element, depth - 1, true);
                }
                List<Object> elements = new ArrayList<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    elements.add(external(element, depth - 1, false));
                }
                return chance(20) ? elements.toArray() : chance(20) ? new LinkedHashSet<>(elements) : elements;
            }
            if (nullable instanceof GraphQLInputObjectType) {
                Map<String, Object> fields = new LinkedHashMap<>();
                List<GraphQLInputObjectField> definitions = schema.getCodeRegistry().getFieldVisibility().getFieldDefinitions((GraphQLInputObjectType) nullable);
                if (((GraphQLInputObjectType) nullable).isOneOf() && !definitions.isEmpty() && !chance(8)) {
                    GraphQLInputObjectField field = depth > 0 ? pick(definitions) : definitions.get(0);
                    fields.put(field.getName(), external(field.getType(), depth - 1, true));
                    return fields;
                }
                for (GraphQLInputObjectField field : definitions) {
                    boolean needed = GraphQLTypeUtil.isNonNull(field.getType()) && !field.hasSetDefaultValue();
                    if (needed ? depth > -4 && !chance(2) : depth > 0 && chance(40)) {
                        fields.put(field.getName(), external(field.getType(), depth - 1, false));
                    }
                }
                if (chance(2)) {
                    fields.put("nope", 1);
                }
                return fields;
            }
            if (nullable instanceof GraphQLEnumType) {
                List<GraphQLEnumValueDefinition> values = ((GraphQLEnumType) nullable).getValues();
                return values.isEmpty() ? "NONE" : pick(values).getName();
            }
            return switch (((GraphQLNamedType) nullable).getName()) {
                case "Int" -> pick(List.<Object>of(5, 6L, new BigInteger("7"), new BigDecimal("8")));
                case "Float" -> pick(List.<Object>of(5, 1.25, new BigDecimal("8.5")));
                case "Boolean" -> random.nextBoolean();
                case "String" -> "raw" + random.nextInt(4);
                case "ID" -> pick(List.<Object>of("id", 5, 6L));
                default -> chance(6) ? pick(List.<Object>of("bad", "boom", "bad0")) : pick(List.<Object>of("any", 3, "nil", Map.of("k", 1), List.of(1, 2)));
            };
        }
    }
}

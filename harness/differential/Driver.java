import com.sun.management.ThreadMXBean;
import graphql.language.AstPrinter;
import graphql.language.Comment;
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Document;
import graphql.language.IgnoredChar;
import graphql.language.IgnoredChars;
import graphql.language.Node;
import graphql.language.NodeBuilder;
import graphql.language.NodeDirectivesBuilder;
import graphql.language.SchemaDefinition;
import graphql.language.SourceLocation;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;

import java.io.StringReader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Compiled separately against each build by {@link Differential}. Uses public API only and renders everything
 * observable about the outcome as text.
 */
public class Driver implements Function<String[], String> {
    private static final Set<String> IGNORED_GETTERS = Set.of("getClass", "getChildren", "getNamedChildren");
    private static final String[] IGNORED = {"\n", "\r", "\r\n", "\n\r", ",", "\t", "\ufeff", "  ", " # one\n", "#\r", "\n#\ud83d\ude00##\r\n#two\n"};
    private static final String[] STRING_PARTS = {"\n", "\n", "\r\n", "\r", " ", "  ", "\t", "a", "b c", "\\n", "\\\"\"\"", "\\u0041", "\ufeff", "\ud83d\ude00", "\u2028", "\f", "\n    ", "\n  x"};
    private static final String[] FLOODS = {"#\n", "# a comment\r\n", "#\n,", ",", " ", "\n", "a ", "a{", "{", "[", "@a ", "$a:", "...", "\"\"", "1 "};
    // The text has to be copied a few times, but a node or token for every few characters takes more than this.
    private static final int MAX_BYTES_PER_LATIN1_CHARACTER = 12;
    private static final int MAX_BYTES_PER_CHARACTER = 32;
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final Map<Class<?>, List<Method>> GETTERS = new ConcurrentHashMap<>();

    @Override
    public String apply(String[] input) {
        String text = input[1];
        int round = Integer.parseInt(input[2]);
        return switch (input[0]) {
            case "parse" -> outcome(() -> parse(text, round));
            case "operation" -> operation(text, new Random(Long.parseLong(input[3]) * 31 + round));
            case "sources" -> sources(text, new Random(Long.parseLong(input[3]) * 31 + round));
            case "fragments" -> fragments(text);
            case "flood" -> flood(text, new Random(Long.parseLong(input[3]) * 31 + round));
            case "directives" -> directives(text, new Random(Long.parseLong(input[3]) * 31 + round));
            case "value" -> outcome(() -> dump(Parser.parseValue(text)));
            case "strings" -> strings(new Random(Long.parseLong(input[3]) * 31 + round));
            case "type" -> outcome(() -> dump(Parser.parseType(text)));
            case "field" -> outcome(() -> dump(Parser.parseFieldDefinition(text)));
            case "execute" -> ExecuteDriver.run(text, round, Long.parseLong(input[3]), false);
            case "executeStress" -> ExecuteDriver.run(text, round, Long.parseLong(input[3]), true);
            case "fetch" -> FetchCases.run(Long.parseLong(input[3]) * 1_000 + round);
            case "request" -> RequestCases.run(Long.parseLong(input[3]) * 1_000 + round);
            case "api" -> ApiCases.run();
            case "cost" -> CostCases.run(round);
            case "memory" -> MemoryCases.run(round);
            case "unload" -> UnloadCases.run(text);
            case "validate" -> ValidateDriver.validate(text, round, Long.parseLong(input[3]));
            case "validateMerging" -> ValidateDriver.merging(round, Long.parseLong(input[3]));
            case "validateLimits" -> ValidateDriver.limits(round, Long.parseLong(input[3]));
            case "validateCost" -> ValidateDriver.cost(round, Long.parseLong(input[3]));
            case "validateScaling" -> ValidateDriver.scaling(round, Long.parseLong(input[3]));
            case "validateCoercion" -> ValidateDriver.coercion(text, round, Long.parseLong(input[3]));
            default -> throw new IllegalArgumentException(input[0]);
        };
    }

    private static String parse(String text, int round) {
        // rotate through the capture options and tight limits so that every combination sees every kind of input
        ParserOptions options = ParserOptions.getDefaultSdlParserOptions().transform(builder -> builder
                .captureIgnoredChars(round % 3 == 0)
                .captureLineComments(round % 5 != 1)
                .captureSourceLocation(round % 7 != 2)
                .redactTokenParserErrorMessages(round % 11 == 3)
                .maxTokens(round % 4 == 1 ? 60 : 1_000_000)
                .maxWhitespaceTokens(round % 6 == 1 ? 80 : 1_000_000)
                .maxRuleDepth(round % 8 == 1 ? 12 : 500)
                .maxCharacters(round % 9 == 1 ? 300 : 10_000_000));
        Document document = Parser.parse(ParserEnvironment.newParserEnvironment().document(text).parserOptions(options).build());
        return dump(document) + "\n" + AstPrinter.printAst(document);
    }

    /**
     * Every way to hand over a document, with limits that are often close to what the document needs.
     */
    private static String operation(String original, Random random) {
        String text = withAstralCharacters(original, random);
        ParserOptions options = limits(ParserOptions.getDefaultOperationParserOptions(), text, random);
        Function<ParserOptions, ParserEnvironment.Builder> environment = it -> ParserEnvironment.newParserEnvironment().parserOptions(it);
        return outcome(() -> dump(Parser.parse(text)))
                + "\n" + outcome(() -> dump(Parser.parse(environment.apply(ParserOptions.getDefaultOperationParserOptions()).document(text).build())))
                + "\n" + outcome(() -> dump(Parser.parse(environment.apply(options).document(text).build())))
                + "\n" + outcome(() -> dump(Parser.parse(environment.apply(options).document(new StringReader(text)).locale(Locale.GERMAN).build())))
                + "\n" + outcome(() -> dump(new Parser().parseDocument(new StringReader(text))));
    }

    private static ParserOptions limits(ParserOptions options, String text, Random random) {
        return options.transform(builder -> builder
                .captureLineComments(random.nextBoolean())
                .captureSourceLocation(random.nextInt(4) != 0)
                .readerTrackData(random.nextInt(4) != 0)
                .redactTokenParserErrorMessages(random.nextInt(4) == 0)
                .maxTokens(limit(text.length() / 2, random))
                .maxWhitespaceTokens(limit(text.length() / 2, random))
                .maxRuleDepth(limit(40, random))
                .maxNumericLiteralCharacters(limit(12, random))
                .maxCharacters(random.nextInt(8) == 0 ? text.length() - 1 + random.nextInt(3) : 10_000_000));
    }

    private static int limit(int bound, Random random) {
        return random.nextInt(3) == 0 ? random.nextInt(bound + 1) : 1_000_000;
    }

    /**
     * Also varies the characters between tokens, which keeps most valid documents valid.
     */
    private static String withAstralCharacters(String text, Random random) {
        if (random.nextBoolean()) {
            return text;
        }
        text = Pattern.compile(" ").matcher(text).replaceAll(match -> random.nextInt(8) == 0 ? IGNORED[random.nextInt(IGNORED.length)] : " ");
        return text.replaceAll("\"([a-zA-Z])", "\"\ud83d\ude00$1\ud83d\ude00").replaceAll("#", "#\ud83d\ude00").replaceAll("\\{ ", "{ # \ud83d\ude00\n");
    }

    /**
     * The text cut into named sources at random places, also in the middle of tokens and line terminators.
     */
    private static String sources(String original, Random random) {
        String text = withAstralCharacters(original, random);
        MultiSourceReader.Builder builder = MultiSourceReader.newMultiSourceReader().trackData(random.nextInt(4) != 0);
        int from = 0;
        for (int i = random.nextInt(4); i > 0; i--) {
            int to = from + random.nextInt(text.length() - from + 1);
            builder.string(text.substring(from, to), "source" + i);
            from = to;
        }
        MultiSourceReader reader = builder.reader(new StringReader(text.substring(from)), random.nextBoolean() ? "last" : null).build();
        ParserOptions options = limits(ParserOptions.getDefaultParserOptions(), text, random);
        return outcome(() -> dump(Parser.parse(ParserEnvironment.newParserEnvironment().document(reader).parserOptions(options).build())))
                + "\n" + reader.getSourceName() + reader.getLineNumber() + " " + reader.getOverallLineNumber() + reader.getData();
    }

    /**
     * Everything that could be a value or a type, that is what follows a colon or an equals sign.
     */
    private static String fragments(String text) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < text.length() && count < 20; i++) {
            if (text.charAt(i) != ':' && text.charAt(i) != '=') {
                continue;
            }
            count++;
            int end = i + 1;
            while (end < text.length() && ")\n$@".indexOf(text.charAt(end)) < 0) {
                end++;
            }
            String candidate = text.substring(i + 1, end);
            out.append(outcome(() -> dump(Parser.parseValue(candidate)))).append('\n');
            out.append(outcome(() -> dump(Parser.parseType(candidate)))).append('\n');
        }
        return out.toString();
    }

    /**
     * Strings and block strings of all shapes: indentation, blank lines at the edges, every line terminator, escapes.
     */
    private static String strings(Random random) {
        StringBuilder text = new StringBuilder();
        for (int i = random.nextInt(24); i > 0; i--) {
            text.append(STRING_PARTS[random.nextInt(STRING_PARTS.length)]);
        }
        return "ok\n" + text + "\n" + outcome(() -> dump(Parser.parseValue("\"\"\"" + text + "\"\"\""))) + "\n" + outcome(() -> dump(Parser.parseValue("\"" + text + "\"")))
                + "\n" + outcome(() -> dump(Parser.parse("\"\"\"" + text + "\"\"\" type A { b: Int }")));
    }

    /**
     * One kind of token repeated far beyond the limits. The exception does not tell how much was done before giving up,
     * so this also checks that a longer flood costs no more than holding its text.
     */
    private static String flood(String text, Random random) {
        String start = random.nextBoolean() ? "" : text.substring(0, random.nextInt(Math.min(text.length(), 1000) + 1));
        String unit = FLOODS[random.nextInt(FLOODS.length)];
        ParserOptions options = ParserOptions.getDefaultParserOptions().transform(builder -> builder
                .captureLineComments(random.nextInt(4) != 0)
                .captureSourceLocation(random.nextInt(4) != 0)
                .readerTrackData(random.nextInt(4) != 0)
                .maxTokens(random.nextInt(300))
                .maxWhitespaceTokens(random.nextInt(300))
                .maxCharacters(Integer.MAX_VALUE));
        boolean reader = random.nextBoolean();
        String shorter = start + unit.repeat(1_000);
        String longer = start + unit.repeat(20_000);
        String outcome = flooded(longer, options, reader);
        if (!outcome.startsWith("graphql.parser.exceptions.ParseCancelledException")) {
            return outcome;
        }
        long bytes = allocated(longer, options, reader) - allocated(shorter, options, reader);
        long bytesPerCharacter = bytes / (longer.length() - shorter.length());
        int limit = start.chars().allMatch(c -> c < 256) ? MAX_BYTES_PER_LATIN1_CHARACTER : MAX_BYTES_PER_CHARACTER;
        return outcome + "\n" + (bytesPerCharacter <= limit ? "bounded" : unit + " takes " + bytesPerCharacter + " bytes per character");
    }

    private static String flooded(String text, ParserOptions options, boolean reader) {
        ParserEnvironment.Builder builder = ParserEnvironment.newParserEnvironment().parserOptions(options);
        ParserEnvironment environment = (reader ? builder.document(new StringReader(text)) : builder.document(text)).build();
        return outcome(() -> dump(Parser.parse(environment)));
    }

    private static long allocated(String text, ParserOptions options, boolean reader) {
        // the lowest of some runs, because the first ones also load classes
        long lowest = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long before = THREADS.getCurrentThreadAllocatedBytes();
            flooded(text, options, reader);
            lowest = Math.min(lowest, THREADS.getCurrentThreadAllocatedBytes() - before);
        }
        return lowest;
    }

    /**
     * Every node of the document that can have directives, looked up by name and rebuilt with directives that the parser
     * would never create.
     */
    private static String directives(String text, Random random) {
        Document document;
        try {
            document = Parser.parse(text);
        } catch (InvalidSyntaxException e) {
            return "invalid";
        }
        StringBuilder out = new StringBuilder("ok");
        ArrayDeque<Node<?>> nodes = new ArrayDeque<>(List.of(document));
        for (int i = 0; i < 200 && !nodes.isEmpty(); i++) {
            Node<?> node = nodes.poll();
            node.getChildren().forEach(nodes::add);
            if (node instanceof DirectivesContainer<?> container) {
                describeDirectives(container, out);
                List<Directive> directives = new ArrayList<>(container.getDirectives());
                for (int j = random.nextInt(3); j >= 0; j--) {
                    directives.add(random.nextInt(directives.size() + 1), switch (random.nextInt(6)) {
                        case 0 -> null;
                        case 1, 2 -> new Directive((String) null);
                        default -> new Directive(random.nextBoolean() ? "a" : "b");
                    });
                }
                describeRebuilt(container, builder -> setDirectives(builder, directives), out);
                describeRebuilt(container, builder -> directives.forEach(directive -> addDirective(builder, directive)), out);
            }
        }
        return out.toString();
    }

    /**
     * Keeps the two steps apart, because it matters whether creating the node fails or using it.
     */
    private static void describeRebuilt(DirectivesContainer<?> node, Consumer<NodeBuilder> change, StringBuilder out) {
        DirectivesContainer<?>[] rebuilt = new DirectivesContainer<?>[1];
        out.append("\nrebuild ").append(outcome(() -> {
            rebuilt[0] = rebuild(node, change);
            return "";
        }));
        if (rebuilt[0] != null) {
            out.append(outcome(() -> describeDirectives(rebuilt[0], new StringBuilder())));
        }
    }

    private static DirectivesContainer<?> rebuild(DirectivesContainer<?> node, Consumer<NodeBuilder> change) throws Exception {
        try {
            return (DirectivesContainer<?>) node.getClass().getMethod("transform", Consumer.class).invoke(node, change);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    // the builder of a schema definition is the only one that does not implement the interface

    private static void setDirectives(NodeBuilder builder, List<Directive> directives) {
        if (builder instanceof SchemaDefinition.Builder schema) {
            schema.directives(directives);
        } else {
            ((NodeDirectivesBuilder) builder).directives(directives);
        }
    }

    private static void addDirective(NodeBuilder builder, Directive directive) {
        if (builder instanceof SchemaDefinition.Builder schema) {
            schema.directive(directive);
        } else {
            ((NodeDirectivesBuilder) builder).directive(directive);
        }
    }

    private static String describeDirectives(DirectivesContainer<?> node, StringBuilder out) {
        out.append('\n').append(node.getClass().getSimpleName()).append(node.getDirectives()).append(node.getDirectivesByName());
        for (String name : List.of("a", "b", "include", "deprecated")) {
            out.append(node.hasDirective(name)).append(node.getDirectives(name));
        }
        return out.append(outcome(() -> "" + node.hasDirective(null))).append(outcome(() -> "" + node.getDirectives(null))).toString();
    }

    interface Action {
        String run() throws Exception;
    }

    static String outcome(Action action) {
        try {
            return "ok " + action.run();
        } catch (InvalidSyntaxException e) {
            return e.getClass().getName() + "\n" + e.getMessage() + "\n" + location(e.getLocation()) + "\n" + e.getSourcePreview() + "\n" + e.getOffendingToken()
                    + "\n" + e.toInvalidSyntaxError().toSpecification();
        } catch (Throwable e) {
            return e.getClass().getName() + "\n" + e.getMessage();
        }
    }

    static String dump(Object value) {
        StringBuilder out = new StringBuilder();
        dump(value, out);
        return out.toString();
    }

    private static void dump(Object value, StringBuilder out) {
        if (value instanceof Node) {
            dumpNode((Node<?>) value, out);
        } else if (value instanceof Collection) {
            out.append('[');
            for (Object element : (Collection<?>) value) {
                dump(element, out);
                out.append(',');
            }
            out.append(']');
        } else if (value instanceof Optional) {
            dump(((Optional<?>) value).orElse(null), out);
        } else if (value instanceof SourceLocation) {
            out.append(location((SourceLocation) value));
        } else if (value instanceof Comment comment) {
            out.append('#').append(comment.getContent()).append('@').append(location(comment.getSourceLocation()));
        } else if (value instanceof Description description) {
            out.append(description.isMultiLine() ? "block:" : "line:").append(description.getContent()).append('@').append(location(description.getSourceLocation()));
        } else if (value instanceof IgnoredChars ignored) {
            dump(ignored.getLeft(), out);
            dump(ignored.getRight(), out);
        } else if (value instanceof IgnoredChar ignored) {
            out.append(ignored.getKind()).append((int) ignored.getValue().charAt(0)).append('@').append(location(ignored.getSourceLocation()));
        } else {
            out.append(value);
        }
    }

    private static void dumpNode(Node<?> node, StringBuilder out) {
        out.append(node.getClass().getSimpleName()).append('{');
        for (Method getter : GETTERS.computeIfAbsent(node.getClass(), Driver::getters)) {
            out.append(getter.getName()).append('=');
            try {
                dump(getter.invoke(node), out);
            } catch (InvocationTargetException e) {
                out.append(e.getCause().getClass().getName());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            out.append(';');
        }
        out.append("children=").append(node.getChildren().size()).append('}');
    }

    private static List<Method> getters(Class<?> type) {
        return Arrays.stream(type.getMethods())
                .filter(method -> method.getParameterCount() == 0 && !Modifier.isStatic(method.getModifiers()) && !method.isBridge())
                .filter(method -> method.getName().startsWith("get") || method.getName().startsWith("is"))
                .filter(method -> !IGNORED_GETTERS.contains(method.getName()) && !Map.class.isAssignableFrom(method.getReturnType()))
                .sorted(Comparator.comparing(Method::getName))
                .toList();
    }

    static String location(SourceLocation location) {
        return location == null ? "null" : location.getLine() + ":" + location.getColumn() + ":" + location.getSourceName();
    }
}

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import javax.tools.ToolProvider;

/**
 * Runs the same inputs through two builds of graphql-java, each in its own class loader, and reports every
 * difference in observable behaviour. The baseline build is the oracle: no expected values are written down.
 * <pre>
 *   java -XX:-OmitStackTraceInFastThrow harness/differential/Differential.java base.jar cand.jar mode corpusFile [mutationsPerDocument] [seed]
 * </pre>
 * The JVM flag keeps the messages of exceptions like NullPointerException, which hot code otherwise loses at some point.
 * The mode {@code fetch} clears the cache of getter functions all the time, and the JVM never unloads the classes of the old ones, whichever
 * build made them. With more than 20 mutations it needs {@code -XX:CompressedClassSpaceSize=3g}. Without
 * {@code -XX:+ExitOnOutOfMemoryError} a run that has no space left ends with status 1 and no message.
 * The mode {@code unload} takes only the two jars. It uses each build with objects that outlive it and checks whether its class loader can
 * still be collected afterwards.
 * <p>
 * A mode names a case of {@code Driver.apply}. With mutations, each document is also corrupted at random so the
 * error paths are compared as thoroughly as the happy path. The {@code execute} and {@code validate} modes keep the document and use the round
 * as a further seed for the generated operation instead. If a mode ends with {@code Cost}, the first line of the outcome is
 * the time in nanoseconds and an allowance. It is a difference if the candidate needs more than one and a half times as long
 * as the baseline plus the allowance.
 */
public class Differential {
    static final String[] TOKENS = {"{", "}", "(", ")", "[", "]", ":", "!", "|", "&", "=", "@", "$", "...", "..", ".", "\"", "\"\"\"",
            "\\", "\\u", "\\u{1F600}", "\\uD83D", "\\n", "#", "# comment\n", "\n", "\r", "\r\n", "\t", " ", ",", "\ufeff", "\ud83d\ude00", "\ud83d", "\u0000", "\u00e9",
            "on", "true", "false", "null", "query", "mutation", "subscription", "fragment", "type", "extend", "input", "enum", "union", "interface",
            "implements", "scalar", "schema", "directive", "repeatable", "name", "_x9", "0", "-0", "01", "12", "-", "1.5", "1.", "1e10", "1.5E-3", "1e", "1a", "\"text\"",
            "\"\"\"block\n  text\"\"\"", "\"\\u0041\"", "description", "__typename", "%", "?", "~", "<", ";"};

    public static void main(String[] args) throws Exception {
        Path source = Path.of(System.getProperty("driver", "harness/differential/Driver.java"));
        String mode = args[2];
        if (mode.equals("unload")) {
            System.exit(unload(args, source) ? 0 : 1);
        }
        Function<String[], String> base = load(Path.of(args[0]), source);
        Function<String[], String> cand = load(Path.of(args[1]), source);
        List<String> corpus = List.of(Files.readString(Path.of(args[3]), StandardCharsets.UTF_8).split("\0"));
        int mutations = args.length > 4 ? Integer.parseInt(args[4]) : 0;
        long seed = args.length > 5 ? Long.parseLong(args[5]) : 1;

        if (mode.equals("api")) {
            // does not depend on any input
            corpus = List.of("");
        } else if (mode.equals("cost") || mode.equals("memory")) {
            System.exit(compareCosts(mode, base, cand) ? 0 : 1);
        }
        List<String> documents = corpus;

        // the engine reports some failures to the thread, which is only noise here
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> { });
        AtomicInteger cases = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        Map<String, AtomicInteger> outcomes = java.util.Collections.synchronizedMap(new TreeMap<>());
        IntStream.range(0, documents.size()).parallel().forEach(index -> {
            Random random = new Random(seed * 1_000_003 + index);
            for (int round = 0; round <= mutations; round++) {
                String text = round == 0 || mode.startsWith("execute") || mode.startsWith("validate") ? documents.get(index) : mutate(documents.get(index), documents, random);
                String[] input = {mode, text, Integer.toString(round), Long.toString(seed * 31 + index)};
                String expected = call(base, input);
                String actual = call(cand, input);
                if (mode.endsWith("Cost")) {
                    String[] compared = compareCost(base, cand, input, expected, actual);
                    expected = compared[0];
                    actual = compared[1];
                }
                cases.incrementAndGet();
                outcomes.computeIfAbsent(expected.lines().findFirst().orElse("").replaceAll("[^A-Za-z. ].*", ""), key -> new AtomicInteger()).incrementAndGet();
                if (!expected.equals(actual) && failures.incrementAndGet() <= 10) {
                    report(index, round, text, expected, actual);
                }
            }
        });
        System.out.println("mode=" + mode + " cases=" + cases + " differences=" + failures + " outcomes=" + outcomes);
        System.exit(failures.get() == 0 ? 0 : 1);
    }

    /**
     * Numbers instead of results, which must not be higher than in the baseline.  For {@code cost} these are bytes: each case is a request that somebody could
     * send to make the engine work hard, and allocation is exact enough for that and does not depend on what else the machine is doing.
     */
    static boolean compareCosts(String mode, Function<String[], String> base, Function<String[], String> cand) {
        boolean good = true;
        for (int round = 0; ; round++) {
            String[] expected = call(base, new String[]{mode, "", Integer.toString(round), "0"}).split("\n");
            String[] actual = call(cand, new String[]{mode, "", Integer.toString(round), "0"}).split("\n");
            if (expected[0].equals("end")) {
                return good;
            }
            boolean worse = expected.length != 2 || actual.length != 2 || Double.parseDouble(actual[1]) > 1.05 * Double.parseDouble(expected[1]);
            good &= !worse;
            System.out.println("mode=" + mode + " " + expected[0] + ": baseline " + expected[expected.length - 1] + ", candidate " + actual[actual.length - 1] + (worse ? " WORSE" : ""));
        }
    }

    /** An object from outside the class loader of the build, like one of a container that a web application is undeployed from */
    public static class Outliving {
        public String getName() {
            return "outliving";
        }
    }

    static boolean unload(String[] args, Path source) throws Exception {
        Thread.currentThread().setContextClassLoader(Outliving.class.getClassLoader());
        List<String> names = List.of(call(load(Path.of(args[0]), source), new String[]{"unload", "names", "0", "0"}).split("\n"));
        List<List<String>> results = new ArrayList<>();
        for (int build = 0; build < 2; build++) {
            Path jar = Path.of(args[build]);
            Path classes = compile(jar, source);
            List<String> outputs = new ArrayList<>();
            List<WeakReference<ClassLoader>> loaders = new ArrayList<>();
            for (String name : names) {
                outputs.add(useOnce(jar, classes, name, loaders));
            }
            for (int i = 0; i < 40 && loaders.stream().anyMatch(loader -> loader.get() != null); i++) {
                System.gc();
                Thread.sleep(50);
            }
            for (int i = 0; i < names.size(); i++) {
                outputs.set(i, outputs.get(i) + (loaders.get(i).get() == null ? " unloaded" : " STILL LOADED"));
            }
            results.add(outputs);
        }
        int differences = 0;
        for (int i = 0; i < names.size(); i++) {
            boolean same = results.get(0).get(i).equals(results.get(1).get(i));
            differences += same ? 0 : 1;
            System.out.println((same ? "same " : "DIFFERENT ") + names.get(i) + ": baseline " + results.get(0).get(i) + (same ? "" : ", candidate " + results.get(1).get(i)));
        }
        System.out.println("mode=unload cases=" + names.size() + " differences=" + differences);
        return differences == 0;
    }

    /** In a method of its own so that no local variable keeps the loader */
    private static String useOnce(Path jar, Path classes, String name, List<WeakReference<ClassLoader>> loaders) throws Exception {
        Function<String[], String> driver = newDriver(jar, classes);
        loaders.add(new WeakReference<>(driver.getClass().getClassLoader()));
        return call(driver, new String[]{"unload", name, "0", "0"});
    }

    /**
     * Replaces the time in both outcomes by a verdict. One measurement says little, so a bad one is repeated.
     */
    static String[] compareCost(Function<String[], String> base, Function<String[], String> cand, String[] input, String expected, String actual) {
        long baseTime = time(expected);
        long candTime = time(actual);
        long allowance = allowance(expected);
        for (int i = 0; i < 9 && isSlow(baseTime, candTime, allowance); i++) {
            baseTime = Math.min(baseTime, time(call(base, input)));
            candTime = Math.min(candTime, time(call(cand, input)));
        }
        String verdict = isSlow(baseTime, candTime, allowance) ? "slow: " + candTime / 1_000 + " us instead of " + baseTime / 1_000 + " us, " : "";
        return new String[]{withoutTime(expected), verdict + withoutTime(actual)};
    }

    static boolean isSlow(long baseTime, long candTime, long allowance) {
        return candTime > baseTime * 3 / 2 + allowance;
    }

    static long time(String outcome) {
        return outcome.matches("(?s)[0-9]+ [0-9]+\n.*") ? Long.parseLong(outcome.substring(0, outcome.indexOf(' '))) : 0;
    }

    static long allowance(String outcome) {
        return outcome.matches("(?s)[0-9]+ [0-9]+\n.*") ? Long.parseLong(outcome.substring(outcome.indexOf(' ') + 1, outcome.indexOf('\n'))) : 0;
    }

    static String withoutTime(String outcome) {
        return outcome.matches("(?s)[0-9]+ [0-9]+\n.*") ? outcome.substring(outcome.indexOf('\n') + 1) : outcome;
    }

    static String call(Function<String[], String> driver, String[] input) {
        try {
            return driver.apply(input);
        } catch (Throwable throwable) {
            return "DRIVER " + throwable;
        }
    }

    static synchronized void report(int index, int round, String text, String expected, String actual) {
        int at = 0;
        while (at < expected.length() && at < actual.length() && expected.charAt(at) == actual.charAt(at)) {
            at++;
        }
        int from = Math.max(0, at - 200);
        System.out.println("=== document " + index + " round " + round + " differs at " + at);
        System.out.println("--- input\n" + (text.length() > 1500 ? text.substring(0, 1500) + "..." : text));
        System.out.println("--- baseline\n" + expected.substring(from, Math.min(expected.length(), at + 300)));
        System.out.println("--- candidate\n" + actual.substring(from, Math.min(actual.length(), at + 300)));
    }

    static String mutate(String text, List<String> corpus, Random random) {
        StringBuilder result = new StringBuilder(text.length() > 20_000 ? text.substring(0, 20_000) : text);
        int edits = 1 + random.nextInt(3);
        for (int i = 0; i < edits; i++) {
            int at = random.nextInt(result.length() + 1);
            switch (random.nextInt(7)) {
                case 0 -> result.delete(at, Math.min(result.length(), at + 1 + random.nextInt(4)));
                case 1, 2 -> result.insert(at, TOKENS[random.nextInt(TOKENS.length)]);
                case 3 -> result.insert(at, " " + TOKENS[random.nextInt(TOKENS.length)] + " ");
                case 4 -> result.setLength(at);
                case 5 -> {
                    int end = Math.min(result.length(), at + random.nextInt(20));
                    result.insert(random.nextInt(result.length() + 1), result.substring(at, end));
                }
                default -> {
                    String other = corpus.get(random.nextInt(corpus.size()));
                    int start = random.nextInt(other.length());
                    result.insert(at, other, start, Math.min(other.length(), start + random.nextInt(40)));
                }
            }
        }
        return result.toString();
    }

    static Function<String[], String> load(Path jar, Path source) throws Exception {
        return newDriver(jar, compile(jar, source));
    }

    static Path compile(Path jar, Path source) throws Exception {
        Path classes = Files.createTempDirectory("differential");
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-nowarn", "-proc:none", "-d", classes.toString(), "-cp", jar.toString(),
                "-sourcepath", source.toAbsolutePath().getParent().toString(), source.toString());
        if (status != 0) {
            throw new IllegalStateException("Driver does not compile against " + jar);
        }
        return classes;
    }

    @SuppressWarnings("unchecked")
    static Function<String[], String> newDriver(Path jar, Path classes) throws Exception {
        URLClassLoader loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), jar.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        return (Function<String[], String>) loader.loadClass("Driver").getDeclaredConstructor().newInstance();
    }
}

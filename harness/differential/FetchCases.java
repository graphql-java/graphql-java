import graphql.Scalars;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLOutputType;
import graphql.schema.LightDataFetcher;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.PropertyDataFetcherHelper;
import graphql.schema.SingletonPropertyDataFetcher;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Reads properties of many kinds of objects in random order, while the static switches are turned on and off and the
 * cache is cleared, so what an earlier read has left in the cache is part of what is compared.
 * <p>
 * Some getters do all of that themselves before they return, so that other reads of the same property start and end while the first one is
 * still busy. That is what threads do to each other, but in an order that is the same for both builds.
 */
public class FetchCases {
    static final String[] NAMES = {"name", "a", "active", "flag", "count", "missing", "secret", "env", "envOnly", "boom", "cce", "checked", "error", "flaky",
            "stat", "nothing", "key", "value", "empty", "size", "length", "bytes", "present", "class", "generic", "over", "url", "URL", "x", "hidden", "inherited",
            "iface", "both", "ordinal", "deep", "field", "Name", "", "getName", "hashCode", "toString", "boxed", "wide", "publicField", "lateField"};
    static final GraphQLOutputType[] TYPES = {Scalars.GraphQLString, Scalars.GraphQLBoolean, GraphQLNonNull.nonNull(Scalars.GraphQLBoolean), Scalars.GraphQLInt, GraphQLNonNull.nonNull(Scalars.GraphQLString)};

    /** The build under test may have a reader that remembers accessors, which has to read exactly what a data fetcher reads */
    private static final Method NEW_READER = findNewReader();

    static String run(long seed) {
        // the switches and the cache are static
        synchronized (FetchCases.class) {
            Random random = new Random(seed);
            boolean accessible = PropertyDataFetcher.setUseSetAccessible(random.nextInt(4) != 0);
            boolean lambda = PropertyDataFetcherHelper.setUseLambdaFactory(random.nextInt(4) != 0);
            boolean negative = PropertyDataFetcher.setUseNegativeCache(random.nextInt(4) != 0);
            PropertyDataFetcher.clearReflectionCache();
            try {
                return sequence(random);
            } finally {
                PropertyDataFetcher.setUseSetAccessible(accessible);
                PropertyDataFetcherHelper.setUseLambdaFactory(lambda);
                PropertyDataFetcher.setUseNegativeCache(negative);
            }
        }
    }

    private static String sequence(Random random) {
        StringBuilder out = new StringBuilder("fetch\n");
        List<Object> objects = objects();
        Map<String, Object> readers = new HashMap<>();
        // few objects and names, so that most reads find something in the cache
        List<Object> someObjects = new ArrayList<>();
        List<String> someNames = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            someObjects.add(objects.get(random.nextInt(objects.size())));
            someNames.add(NAMES[random.nextInt(NAMES.length)]);
        }
        Runnable step = () -> step(random, out, someObjects, someNames, readers);
        if (random.nextInt(3) == 0) {
            for (int i = 0; i < 6; i++) {
                someObjects.set(i, i % 2 == 0 ? new Busy(random, step) : new BusyWithEnv(random, step));
                someNames.set(i, i < 4 ? "busy" : "idle");
            }
        }
        for (int i = 0; i < 60; i++) {
            step.run();
        }
        return out.toString();
    }

    private static void step(Random random, StringBuilder out, List<Object> someObjects, List<String> someNames, Map<String, Object> readers) {
        switch (random.nextInt(40)) {
            case 0 -> out.append("clear\n").append(clear());
            case 1 -> out.append("accessible ").append(PropertyDataFetcher.setUseSetAccessible(random.nextBoolean())).append('\n');
            case 2 -> out.append("lambda ").append(PropertyDataFetcherHelper.setUseLambdaFactory(random.nextBoolean())).append('\n');
            case 3 -> out.append("negative ").append(PropertyDataFetcher.setUseNegativeCache(random.nextBoolean())).append('\n');
            default -> read(random, out, someObjects.get(random.nextInt(6)), someNames.get(random.nextInt(6)), readers);
        }
    }

    private static String clear() {
        PropertyDataFetcher.clearReflectionCache();
        return "";
    }

    private static void read(Random random, StringBuilder out, Object source, String name, Map<String, Object> readers) {
        int typeIndex = random.nextInt(TYPES.length);
        GraphQLOutputType type = TYPES[typeIndex];
        boolean validName = name.matches("[A-Za-z]+");
        GraphQLFieldDefinition field = GraphQLFieldDefinition.newFieldDefinition().name(validName ? name : "f").type(type).build();
        DataFetchingEnvironment environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment().source(source).fieldDefinition(field).fieldType(type).build();
        Supplier<DataFetchingEnvironment> supplier = random.nextInt(8) == 0 ? () -> null : () -> environment;
        PropertyDataFetcher<Object> fetcher = PropertyDataFetcher.fetching(name);
        DataFetcher<?> singleton = SingletonPropertyDataFetcher.singleton();
        int how = random.nextInt(6);
        out.append(source == null ? "null" : source.getClass().getName().replaceAll("[/$]?0x.*|\\$\\$Lambda.*", "")).append('.').append(name).append(" type ").append(typeIndex).append(" how ").append(how).append(": ");
        try {
            Object value = switch (how) {
                case 0 -> fetcher.get(environment);
                case 1 -> readOrFetch(readers, "p" + name + typeIndex, fetcher, field, source, supplier);
                case 2 -> singleton.get(environment);
                case 3, 4 -> readOrFetch(readers, "s" + name + typeIndex, singleton, field, source, supplier);
                default -> source == null ? null : PropertyDataFetcherHelper.getPropertyValue(name, source, type);
            };
            render(name.equals("hashCode") || name.equals("toString") ? value != null : value, out);
        } catch (Throwable e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                out.append(t.getClass().getName()).append(": ").append(String.valueOf(t.getMessage()).replaceAll("@[0-9a-f]+", "@")).append(" <- ");
            }
        }
        out.append('\n');
    }

    private static Object readOrFetch(Map<String, Object> readers, String key, DataFetcher<?> fetcher, GraphQLFieldDefinition field, Object source, Supplier<DataFetchingEnvironment> supplier) throws Throwable {
        if (NEW_READER == null) {
            return ((LightDataFetcher<?>) fetcher).get(field, source, supplier);
        }
        try {
            Object reader = readers.get(key);
            if (reader == null) {
                readers.put(key, reader = NEW_READER.invoke(null, fetcher, field));
            }
            return reader.getClass().getMethod("read", Object.class, Supplier.class).invoke(reader, source, supplier);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Method findNewReader() {
        try {
            return PropertyDataFetcherHelper.class.getMethod("newPropertyReader", DataFetcher.class, GraphQLFieldDefinition.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static void render(Object value, StringBuilder out) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Enum) {
            out.append(value);
        } else if (value instanceof byte[] bytes) {
            out.append("bytes ").append(bytes.length);
        } else {
            out.append("a ").append((value instanceof Class<?> type ? type : value.getClass()).getName().replaceAll("0x[0-9a-f]+|\\$\\$Lambda.*", ""));
        }
    }

    private static List<Object> objects() {
        List<Object> all = new ArrayList<>(List.of(new PublicPojo(), new HiddenPojo(), new SubPojo(), new HiddenImpl(), new HiddenDeepImpl(), new PublicRecord("rec", true, 3), new HiddenRecord("hrec", 4),
                new WithEnv(), new WithEnvOnly(), new Throwing(), new Booleans(), new Fields(), new SubFields(), new Statics(), new Overloads(), new GenericChild(), Kind.ONE, Kind.TWO,
                new HashMap<>(Map.of("name", "mapped", "count", 7)), new TreeMap<>(Map.of("k", "v")).firstEntry(), Map.entry("k2", "v2"), "text", Optional.of("o"), List.of(1, 2), new Object(), 42,
                new Private(), new Oddities()));
        all.add(new PublicPojo() {
            @Override
            public String getName() {
                return "anonymous";
            }
        });
        Supplier<String> lambda = () -> "supplied";
        all.add(lambda);
        all.add(null);
        return all;
    }

    public static class PublicPojo {
        private String secret = "s3cret";
        public String getName() { return "pojo"; }
        public String name() { return "recordLike"; }
        public String getA() { return "A"; }
        public int getCount() { return 1; }
        public long getWide() { return 1L << 40; }
        public boolean isActive() { return true; }
        public Boolean getBoxed() { return null; }
        public void getNothing() { }
        public String getURL() { return "URL"; }
        String getHidden() { return "package"; }
        private String getX() { return "private getX"; }
    }

    static class HiddenPojo {
        public String getName() { return "hidden"; }
        public boolean getFlag() { return true; }
        protected String getSecret() { return "protected"; }
        int count = 12;
    }

    public static class SubPojo extends HiddenPojo {
        public String getInherited() { return "sub"; }
        @Override
        protected String getSecret() { return "sub protected"; }
    }

    public interface Iface {
        String getName();
        default String getIface() { return "default method"; }
        default String iface(int x) { return "with int"; }
        default String getEnv(DataFetchingEnvironment environment) { return "iface env " + (environment != null); }
        static String getStat() { return "static on interface"; }
    }

    interface HiddenIface extends Iface {
        default String getDeep() { return "deep"; }
    }

    static class HiddenImpl implements Iface {
        public String getName() { return "impl"; }
    }

    private static class HiddenDeepImpl implements HiddenIface {
        public String getName() { return "deep impl"; }
        public String getValue() { return "only on private class"; }
    }

    public record PublicRecord(String name, boolean active, int count) {
        public String getName() { return "getter on record"; }
    }

    record HiddenRecord(String name, int size) { }

    public static class WithEnv {
        public String getEnv(DataFetchingEnvironment environment) { return "env " + environment.getSource().getClass().getSimpleName(); }
        public String getEnv() { return "no env"; }
        public String getOver(DataFetchingEnvironment environment) { return "over env"; }
        public String getOver(String other) { return "over string"; }
    }

    public static class WithEnvOnly {
        public String getEnvOnly(DataFetchingEnvironment environment) { return "envOnly " + environment.getSource().getClass().getSimpleName(); }
        String getSecret(DataFetchingEnvironment environment) { return "secret env"; }
        public String env = "field behind env";
        public String envOnly = "field with the same name";
    }

    public static class Throwing {
        private int calls;
        public String getBoom() { throw new IllegalStateException("boom"); }
        public String getCce() { throw new ClassCastException("cce"); }
        public String getChecked() throws IOException { throw new IOException("checked"); }
        public String getError() { throw new NoClassDefFoundError("linkage"); }
        public String getFlaky() {
            if (calls++ % 3 != 2) {
                throw new IllegalArgumentException("flaky " + calls);
            }
            return "worked " + calls;
        }
    }

    /** Its getters read other properties, turn switches and clear the cache before they return or throw something */
    public static class Busy {
        private static int depth;
        private final Random random;
        private final Runnable step;

        Busy(Random random, Runnable step) {
            this.random = random;
            this.step = step;
        }

        public String getBusy() { return work("busy"); }
        public String getIdle() { return "idle"; }

        String work(String result) {
            if (depth < 3) {
                depth++;
                try {
                    for (int i = random.nextInt(4); i > 0; i--) {
                        step.run();
                    }
                } finally {
                    depth--;
                }
            }
            return switch (random.nextInt(6)) {
                case 0, 1 -> throw new ClassCastException("busy");
                case 2 -> throw new NoClassDefFoundError("busy");
                case 3 -> throw new IllegalStateException("busy");
                default -> result;
            };
        }
    }

    public static class BusyWithEnv extends Busy {
        BusyWithEnv(Random random, Runnable step) {
            super(random, step);
        }

        public String getBusy(DataFetchingEnvironment environment) { return work("busy with env"); }
        public boolean isIdle() { return work("is idle") != null; }
        public String idle = "idle field";
    }

    public static class Booleans {
        public boolean isFlag() { return true; }
        public boolean getFlag() { return false; }
        public Boolean isActive() { return true; }
        public String isBoth() { return "is"; }
        public String getBoth() { return "get"; }
        public boolean isA() { return true; }
        boolean isHidden() { return true; }
        String getHidden() { return "get hidden"; }
    }

    public static class Fields {
        public String publicField = "public";
        private String field = "private";
        String secret = "package";
        public static String stat = "static field";
        public final int count = 9;
    }

    static class SubFields extends Fields {
        private String name = "sub field";
    }

    public static class Statics {
        public static String getStat() { return "static getter"; }
        public static String stat() { return "static record like"; }
        static String getHidden() { return "static hidden"; }
        public static String name() { return "static name"; }
    }

    public static class Overloads {
        public String over(int x) { return "int"; }
        public String getOver(int x) { return "int getter"; }
        public String getOver() { return "getter"; }
        public String size() { return "size"; }
        public Void nothing() { return null; }
        public void name() { }
    }

    public static class Generic<T> {
        public T getGeneric() { return null; }
        public Object getName() { return "generic name"; }
    }

    public static class GenericChild extends Generic<String> {
        @Override
        public String getGeneric() { return "bridged"; }
        @Override
        public String getName() { return "covariant"; }
    }

    public enum Kind {
        ONE, TWO {
            @Override
            public String getName() { return "two"; }
        };
        public String getName() { return "one"; }
    }

    private static class Private {
        private final String name = "private field of private class";
        private String getValue() { return "private getter of private class"; }
        private boolean isActive() { return true; }
    }

    public static class Oddities {
        public String get() { return "get"; }
        public String is() { return "is"; }
        public String getx() { return "lower getx"; }
        public String X() { return "upper X"; }
        public String Name() { return "upper Name"; }
        public String getClass(int x) { return "class with int"; }
    }
}

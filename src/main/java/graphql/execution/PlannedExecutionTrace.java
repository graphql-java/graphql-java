package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;

/** Optional diagnostic counters. Install a fresh instance under this class in the request's GraphQLContext. */
@Internal
@NullMarked
public final class PlannedExecutionTrace {
    private static final boolean REPORT_ROUTES = Boolean.getBoolean("graphql.execution.v2.trace");
    private final ConcurrentMap<String, LongAdder> counters = new ConcurrentHashMap<>();

    // The suite can report actual engine entry points without modifying contract fixtures or logging query data.
    public static void route(ExecutionContext context, String route) {
        if (REPORT_ROUTES) {
            System.getLogger(PlannedExecutionTrace.class.getName()).log(System.Logger.Level.INFO, "Execution route " + route);
        }
        record(context, route);
    }

    public static void record(ExecutionContext context, String path) {
        PlannedExecutionTrace trace = context.getGraphQLContext().get(PlannedExecutionTrace.class);
        if (trace != null) {
            trace.record(path);
        }
    }

    public void record(String path) {
        counters.computeIfAbsent(path, ignored -> new LongAdder()).increment();
    }

    public long count(String path) {
        @Nullable LongAdder counter = counters.get(path);
        return counter == null ? 0 : counter.sum();
    }
}

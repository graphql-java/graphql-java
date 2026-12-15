package graphql.execution;

import graphql.Internal;
import graphql.language.OperationDefinition;
import graphql.schema.GraphQLSchema;
import graphql.util.LockKit;
import org.jspecify.annotations.NullMarked;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** A bounded cache of operation identities. Readers never take the insertion lock. */
@Internal
@NullMarked
public final class PlannedOperationCache {
    private static final int DEFAULT_CAPACITY = Integer.getInteger("graphql.execution.v2.cacheSize", 128);
    private final GraphQLSchema schema;
    private final int capacity;
    private final Map<OperationDefinition, PlannedOperation> operations = new ConcurrentHashMap<>();
    private final Deque<OperationDefinition> order = new ArrayDeque<>();
    private final LockKit.ReentrantLock insert = new LockKit.ReentrantLock();

    public PlannedOperationCache(GraphQLSchema schema) {
        this(schema, DEFAULT_CAPACITY);
    }

    public PlannedOperationCache(GraphQLSchema schema, int capacity) {
        this.schema = schema;
        this.capacity = Math.min(Math.max(0, capacity), 4096);
    }

    public PlannedSelectionSet get(ExecutionContext context, Function<PlannedCompilation, PlannedSelectionSet> compile) {
        OperationDefinition operation = context.getOperationDefinition();
        // Use only the standard identity equality and hash code. A custom AST can override either.
        if (schema != context.getGraphQLSchema() || capacity == 0 || operation.getClass() != OperationDefinition.class) {
            PlannedExecutionTrace.record(context, "bypass");
            return compile.apply(new PlannedCompilation());
        }
        PlannedOperation existing = operations.get(operation);
        if (existing == null) {
            PlannedOperation created = new PlannedOperation(context);
            existing = insert.callLocked(() -> install(operation, created));
        }
        // Two documents can share an operation node but use different fragments.
        if (!existing.matches(context)) {
            PlannedExecutionTrace.record(context, "bypass");
            return compile.apply(new PlannedCompilation());
        }
        return existing.select(context, compile);
    }

    // Only bookkeeping runs under the lock, never document traversal or application code.
    private PlannedOperation install(OperationDefinition operation, PlannedOperation created) {
        PlannedOperation current = operations.get(operation);
        if (current != null) {
            return current;
        }
        if (order.size() == capacity) {
            operations.remove(order.removeFirst());
        }
        order.addLast(operation);
        operations.put(operation, created);
        return created;
    }
}

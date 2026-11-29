package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStrategyParameters;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class ObjectCompletionStrategy extends AsyncExecutionStrategy {

    private final AtomicInteger invocations = new AtomicInteger();
    private List<String> fields;

    @Override
    public Object executeObject(ExecutionContext context, ExecutionStrategyParameters parameters) {
        invocations.incrementAndGet();
        fields = List.copyOf(parameters.getFields().getKeys());
        return Map.of("name", "from query strategy");
    }

    public int getInvocations() {
        return invocations.get();
    }

    public List<String> getFields() {
        return fields;
    }
}

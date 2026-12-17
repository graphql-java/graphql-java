package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStrategyParameters;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

@Internal
public final class RecordingExecutionStrategy extends AsyncExecutionStrategy {

    private final String name;
    private final List<ExecutionContext> contexts = new CopyOnWriteArrayList<>();

    public RecordingExecutionStrategy(String name) {
        this.name = name;
    }

    @Override
    public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
        contexts.add(context);
        return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                .data(Map.of("value", name)).build());
    }

    public List<ExecutionContext> getContexts() {
        return List.copyOf(contexts);
    }
}

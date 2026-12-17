package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Internal
public final class AsyncLifecycleInstrumentation extends SimplePerformantInstrumentation implements InstrumentationState {

    private final CompletableFuture<Void> gate;
    private final boolean stateCreation;

    public AsyncLifecycleInstrumentation(CompletableFuture<Void> gate, boolean stateCreation) {
        this.gate = gate;
        this.stateCreation = stateCreation;
    }

    @Override
    public @Nullable CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
        return stateCreation ? gate.thenApply(ignored -> this) : null;
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(
            ExecutionResult result, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        if (stateCreation) {
            return CompletableFuture.completedFuture(result);
        }
        return gate.thenApply(ignored -> result.transform(builder -> builder.data(Map.of("hello", "world-modified"))));
    }
}

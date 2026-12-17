package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

@Internal
public final class TransformOperationResult extends SimplePerformantInstrumentation {
    private final UnaryOperator<ExecutionResult> transformation;
    private @Nullable ExecutionResult original;

    public TransformOperationResult(UnaryOperator<ExecutionResult> transformation) {
        this.transformation = transformation;
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(
            ExecutionResult result, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        original = result;
        return CompletableFuture.completedFuture(transformation.apply(result));
    }

    public @Nullable ExecutionResult getOriginal() {
        return original;
    }
}

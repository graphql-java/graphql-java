package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.normalized.ExecutableNormalizedOperation;
import org.jspecify.annotations.Nullable;

@Internal
public final class ExecutionNormalizationCapture extends SimplePerformantInstrumentation {

    private @Nullable ExecutableNormalizedOperation operation;

    @Override
    public ExecutionContext instrumentExecutionContext(ExecutionContext executionContext, InstrumentationExecutionParameters parameters,
                                                        @Nullable InstrumentationState state) {
        operation = executionContext.getNormalizedQueryTree().get();
        return executionContext;
    }

    public @Nullable ExecutableNormalizedOperation getOperation() {
        return operation;
    }
}

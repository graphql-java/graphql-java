package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.ResultPath;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import org.jspecify.annotations.Nullable;

@Internal
public final class RootResultPathCapture extends SimplePerformantInstrumentation {
    private @Nullable ResultPath path;

    @Override
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(
            InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        path = parameters.getExecutionStrategyParameters().getPath();
        return super.beginExecutionStrategy(parameters, state);
    }

    public @Nullable ResultPath getPath() {
        return path;
    }
}

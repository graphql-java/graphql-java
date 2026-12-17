package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;

@Internal
public final class FieldValuesInstrumentation extends SimplePerformantInstrumentation {

    private final Runnable callback;

    public FieldValuesInstrumentation(Runnable callback) {
        this.callback = callback;
    }

    @Override
    public ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters,
                                                                            InstrumentationState state) {
        return new FieldValuesCallback(callback);
    }
}

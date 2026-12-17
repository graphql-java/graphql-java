package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;

import java.util.List;

@Internal
public final class ExecutionMetadataCapture extends SimplePerformantInstrumentation {
    private ExecutionStrategyParameters parameters;
    private List<FieldValueInfo> fields;

    @Override
    public ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters input,
                                                                            InstrumentationState state) {
        parameters = input.getExecutionStrategyParameters();
        return new FieldValuesCallback(() -> { }, values -> fields = List.copyOf(values));
    }

    public ExecutionStrategyParameters getParameters() {
        return parameters;
    }

    public List<FieldValueInfo> getFields() {
        return fields;
    }
}

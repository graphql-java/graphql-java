package graphql.contract.helper;

import graphql.ExecutionInput;
import graphql.Internal;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

@Internal
public final class CancelAtExecutionStage extends SimplePerformantInstrumentation implements ExecuteObjectInstrumentationContext {

    private final ExecutionInput input;
    private final String stage;

    public CancelAtExecutionStage(ExecutionInput input, String stage) {
        this.input = input;
        this.stage = stage;
    }

    @Override
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(
            InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        cancelAt("execution strategy");
        return null;
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldExecution(
            InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        cancelAt("field execution");
        return null;
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldCompletion(
            InstrumentationFieldCompleteParameters parameters, @Nullable InstrumentationState state) {
        cancelAt("field completion");
        return null;
    }

    @Override
    public ExecuteObjectInstrumentationContext beginExecuteObject(
            InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        return this;
    }

    @Override
    public void onFieldValuesInfo(List<FieldValueInfo> fields) {
        cancelAt("nested values gathered");
    }

    @Override
    public void onDispatched() {
    }

    @Override
    public void onCompleted(@Nullable Map<String, Object> result, @Nullable Throwable error) {
    }

    private void cancelAt(String phase) {
        if (stage.equals(phase)) {
            input.cancel();
        }
    }
}

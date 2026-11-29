package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.SimpleInstrumentationContext;

import java.util.List;

@Internal
public final class DispatchFailureCallback extends SimpleInstrumentationContext<ExecutionResult>
        implements ExecutionStrategyInstrumentationContext {
    private final Runnable onValues;
    private final Runnable onFailure;

    public DispatchFailureCallback(Runnable onValues, Runnable onFailure) {
        this.onValues = onValues;
        this.onFailure = onFailure;
    }

    @Override
    public void onFieldValuesInfo(List<FieldValueInfo> values) {
        onValues.run();
    }

    @Override
    public void onFieldValuesException() {
        onFailure.run();
    }
}

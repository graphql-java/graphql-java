package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.SimpleInstrumentationContext;

import java.util.List;
import java.util.function.Consumer;

@Internal
public final class FieldValuesCallback extends SimpleInstrumentationContext<ExecutionResult>
        implements ExecutionStrategyInstrumentationContext {

    private final Runnable onValues;
    private final Consumer<List<FieldValueInfo>> capture;

    public FieldValuesCallback(Runnable onValues) {
        this(onValues, values -> { });
    }

    public FieldValuesCallback(Runnable onValues, Consumer<List<FieldValueInfo>> capture) {
        this.onValues = onValues;
        this.capture = capture;
    }

    @Override
    public void onFieldValuesInfo(List<FieldValueInfo> fieldValueInfos) {
        capture.accept(fieldValueInfos);
        onValues.run();
    }
}

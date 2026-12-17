package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;

import java.util.function.Consumer;

@Internal
public final class ExecutionContextCapture extends SimplePerformantInstrumentation {

    private ExecutionContext context;
    private final Consumer<ExecutionContext> onOperation;

    public ExecutionContextCapture() {
        this(context -> { });
    }

    public ExecutionContextCapture(Consumer<ExecutionContext> onOperation) {
        this.onOperation = onOperation;
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                         InstrumentationState state) {
        context = parameters.getExecutionContext();
        onOperation.accept(context);
        return super.beginExecuteOperation(parameters, state);
    }

    public ExecutionContext getContext() {
        return context;
    }
}

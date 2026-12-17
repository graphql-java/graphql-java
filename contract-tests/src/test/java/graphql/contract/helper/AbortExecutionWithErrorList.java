package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.AbortExecutionException;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import org.jspecify.annotations.Nullable;

@Internal
public final class AbortExecutionWithErrorList extends SimplePerformantInstrumentation {

    private final AbortExecutionException exception;

    public AbortExecutionWithErrorList(AbortExecutionException exception) {
        this.exception = exception;
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(
            InstrumentationExecuteOperationParameters parameters, @Nullable InstrumentationState state) {
        throw exception;
    }
}

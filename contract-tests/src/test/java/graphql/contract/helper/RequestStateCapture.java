package graphql.contract.helper;

import graphql.ExecutionInput;
import graphql.Internal;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

@Internal
public final class RequestStateCapture extends SimplePerformantInstrumentation {

    private ExecutionInput input;

    @Override
    public @Nullable CompletableFuture<InstrumentationState> createStateAsync(
            InstrumentationCreateStateParameters parameters) {
        input = parameters.getExecutionInput();
        return null;
    }

    public ExecutionInput getInput() {
        return input;
    }
}

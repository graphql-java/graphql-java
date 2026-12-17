package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class SubscriptionMappingFailure extends SimplePerformantInstrumentation {

    private final boolean asynchronous;
    private final RuntimeException failure;
    private final AtomicInteger eventIndex = new AtomicInteger();

    public SubscriptionMappingFailure(boolean asynchronous, RuntimeException failure) {
        this.asynchronous = asynchronous;
        this.failure = failure;
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters,
                                                                              InstrumentationState state) {
        if (eventIndex.getAndIncrement() == 5 && !asynchronous) {
            throw failure;
        }
        return super.beginSubscribedFieldEvent(parameters, state);
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult result,
                                                                       InstrumentationExecutionParameters parameters,
                                                                       InstrumentationState state) {
        if (asynchronous && result.getData() instanceof Map<?, ?> data
                && data.get("message") instanceof Map<?, ?> message && "sender5".equals(message.get("sender"))) {
            return CompletableFuture.failedFuture(failure);
        }
        return CompletableFuture.completedFuture(result);
    }
}

package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.execution.instrumentation.SimpleInstrumentationContext.whenCompleted;

@Internal
public final class InstrumentedSubscription extends SimplePerformantInstrumentation {

    private final List<String> fieldEvents = new CopyOnWriteArrayList<>();
    private final List<InstrumentationReactiveResultsParameters.ResultType> streamTypes = new CopyOnWriteArrayList<>();
    private final List<Throwable> streamFailures = new CopyOnWriteArrayList<>();
    private final AtomicInteger completedStreams = new AtomicInteger();
    private final AtomicInteger instrumentedResults = new AtomicInteger();
    private ExecutionContext executionContext;

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                         InstrumentationState state) {
        executionContext = parameters.getExecutionContext();
        return super.beginExecuteOperation(parameters, state);
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters,
                                                                              InstrumentationState state) {
        String field = parameters.getField().getName();
        fieldEvents.add("begin " + field);
        return whenCompleted((result, failure) -> fieldEvents.add("complete " + field));
    }

    @Override
    public InstrumentationContext<Void> beginReactiveResults(InstrumentationReactiveResultsParameters parameters,
                                                             InstrumentationState state) {
        streamTypes.add(parameters.getResultType());
        return whenCompleted((result, error) -> {
            if (error != null) {
                streamFailures.add(error);
            }
            completedStreams.incrementAndGet();
        });
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult result,
                                                                       InstrumentationExecutionParameters parameters,
                                                                       InstrumentationState state) {
        instrumentedResults.incrementAndGet();
        return CompletableFuture.completedFuture(result);
    }

    public List<String> getFieldEvents() {
        return List.copyOf(fieldEvents);
    }

    public List<InstrumentationReactiveResultsParameters.ResultType> getStreamTypes() {
        return List.copyOf(streamTypes);
    }

    public List<Throwable> getStreamFailures() {
        return List.copyOf(streamFailures);
    }

    public int getCompletedStreams() {
        return completedStreams.get();
    }

    public int getInstrumentedResults() {
        return instrumentedResults.get();
    }

    public ExecutionContext getExecutionContext() {
        return executionContext;
    }
}

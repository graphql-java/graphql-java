package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;

import java.util.concurrent.CompletableFuture;

@Internal
public class ResponseStateInstrumentation extends SimplePerformantInstrumentation {
    private final String extensionName;
    private final InstrumentationState state = new ResponseMarkerState();

    public ResponseStateInstrumentation(String extensionName) {
        this.extensionName = extensionName;
    }

    @Override
    public InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
        return state;
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult result,
                                                                         InstrumentationExecutionParameters parameters,
                                                                         InstrumentationState suppliedState) {
        return CompletableFuture.completedFuture(result.transform(builder ->
                builder.addExtension(extensionName, suppliedState == state)));
    }
}

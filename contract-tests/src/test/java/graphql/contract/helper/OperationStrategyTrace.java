package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;

import java.util.List;

@Internal
public final class OperationStrategyTrace extends OperationTraceContext<ExecutionResult>
        implements ExecutionStrategyInstrumentationContext {

    public OperationStrategyTrace(List<String> calls) {
        super("execution-strategy", calls);
    }
}

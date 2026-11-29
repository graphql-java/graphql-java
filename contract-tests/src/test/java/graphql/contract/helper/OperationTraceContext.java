package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationContext;

import java.util.List;

@Internal
public class OperationTraceContext<T> implements InstrumentationContext<T> {
    private final String phase;
    private final List<String> calls;

    public OperationTraceContext(String phase, List<String> calls) {
        this.phase = phase;
        this.calls = calls;
    }

    @Override
    public void onDispatched() {
        calls.add("dispatch:" + phase);
    }

    @Override
    public void onCompleted(T result, Throwable failure) {
        calls.add("end:" + phase);
    }
}

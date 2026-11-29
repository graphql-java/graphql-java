package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class LegacyFieldFetchInstrumentation implements Instrumentation {
    private final List<String> calls = new ArrayList<>();

    @Override
    public InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters,
                                                            InstrumentationState state) {
        return new OperationTraceContext<>(parameters.getField().getName(), calls);
    }

    public List<String> getCalls() {
        return List.copyOf(calls);
    }
}

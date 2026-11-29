package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;

import java.util.List;
import java.util.Map;

@Internal
public final class OperationObjectTrace extends OperationTraceContext<Map<String, Object>>
        implements ExecuteObjectInstrumentationContext {

    public OperationObjectTrace(List<String> calls) {
        super("execute-object", calls);
    }
}

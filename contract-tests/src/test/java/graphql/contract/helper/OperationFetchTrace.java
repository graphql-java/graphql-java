package graphql.contract.helper;

import graphql.GraphQLError;
import graphql.Internal;
import graphql.execution.DataFetcherResult;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;

import java.util.List;

@Internal
public final class OperationFetchTrace extends OperationTraceContext<Object> implements FieldFetchingInstrumentationContext {
    private final String field;
    private final List<String> calls;
    private final List<Throwable> failures;
    private final List<String> handled;

    public OperationFetchTrace(String field, List<String> calls, List<Throwable> failures, List<String> handled) {
        super("fetch-" + field, calls);
        this.field = field;
        this.calls = calls;
        this.failures = failures;
        this.handled = handled;
    }

    @Override
    public void onCompleted(Object result, Throwable failure) {
        super.onCompleted(result, failure);
        if (failure != null) {
            failures.add(failure);
        }
    }

    @Override
    public void onExceptionHandled(DataFetcherResult<Object> result) {
        calls.add("handled:fetch-" + field);
        handled.addAll(result.getErrors().stream().map(GraphQLError::getMessage).toList());
    }
}

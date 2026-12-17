package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.DataFetcherResult;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class ArgumentCoercionFetchInstrumentation extends SimplePerformantInstrumentation
        implements FieldFetchingInstrumentationContext {

    private final List<String> events = new ArrayList<>();

    public List<String> getEvents() {
        return List.copyOf(events);
    }

    @Override
    public FieldFetchingInstrumentationContext beginFieldFetching(
            InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        return this;
    }

    @Override
    public void onDispatched() {
        events.add("dispatched");
    }

    @Override
    public void onFetchedValue(@Nullable Object value) {
        events.add("fetched");
    }

    @Override
    public void onExceptionHandled(DataFetcherResult<Object> result) {
        events.add("handled");
    }

    @Override
    public void onCompleted(@Nullable Object result, @Nullable Throwable throwable) {
        events.add("completed");
    }
}

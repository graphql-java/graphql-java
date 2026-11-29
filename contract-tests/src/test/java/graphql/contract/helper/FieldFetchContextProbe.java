package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;

import java.util.concurrent.CompletableFuture;

@Internal
public final class FieldFetchContextProbe extends SimplePerformantInstrumentation {
    private final Instrumentation delegate;
    private FieldFetchingInstrumentationContext actual;
    private InstrumentationState actualState;

    public FieldFetchContextProbe(Instrumentation delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
        return delegate.createStateAsync(parameters);
    }

    @Override
    public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                 InstrumentationState state) {
        actualState = state;
        actual = delegate.beginFieldFetching(parameters, state);
        return actual;
    }

    public FieldFetchingInstrumentationContext getActual() {
        return actual;
    }

    public InstrumentationState getActualState() {
        return actualState;
    }
}

package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;

@Internal
public final class ReturnFieldFetchContext extends SimplePerformantInstrumentation {
    private final FieldFetchingInstrumentationContext context;

    public ReturnFieldFetchContext(FieldFetchingInstrumentationContext context) {
        this.context = context;
    }

    @Override
    public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                 InstrumentationState state) {
        return context;
    }
}

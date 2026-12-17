package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;

@Internal
public final class FieldCompletionFailure extends SimplePerformantInstrumentation {

    private final String field;
    private final RuntimeException failure;

    public FieldCompletionFailure(String field, RuntimeException failure) {
        this.field = field;
        this.failure = failure;
    }

    @Override
    public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters,
                                                                InstrumentationState state) {
        if (field.equals(parameters.getField().getName())) {
            throw failure;
        }
        return super.beginFieldCompletion(parameters, state);
    }

    @Override
    public InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters,
                                                                    InstrumentationState state) {
        if (field.equals(parameters.getField().getName())) {
            throw failure;
        }
        return super.beginFieldListCompletion(parameters, state);
    }
}

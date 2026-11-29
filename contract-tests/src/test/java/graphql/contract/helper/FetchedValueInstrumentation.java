package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.FetchedValue;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;

@Internal
public final class FetchedValueInstrumentation extends SimplePerformantInstrumentation {

    private FetchedValue fetched;

    @Override
    public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters,
                                                                InstrumentationState state) {
        if (parameters.getFetchedObject() instanceof FetchedValue fetchedValue) {
            fetched = fetchedValue;
        }
        return super.beginFieldCompletion(parameters, state);
    }

    public FetchedValue getFetched() {
        return fetched;
    }
}

package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.AbortExecutionException;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;

import java.util.List;

@Internal
public final class FieldFetchAbortInstrumentation extends SimplePerformantInstrumentation {

    @Override
    public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                  InstrumentationState state) {
        ValidationError error = ValidationError.newValidationError()
                .validationErrorType(ValidationErrorType.UnknownType).description("Unknown type encountered").build();
        throw new AbortExecutionException(List.of(error));
    }
}

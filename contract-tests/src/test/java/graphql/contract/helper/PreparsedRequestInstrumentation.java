package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.language.Document;
import graphql.validation.ValidationError;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class PreparsedRequestInstrumentation extends SimplePerformantInstrumentation {

    private final List<String> events = new ArrayList<>();
    private final List<String> operationQueries = new ArrayList<>();

    @Override
    public InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters,
                                                                    InstrumentationState state) {
        events.add("execute");
        return super.beginExecution(parameters, state);
    }

    @Override
    public InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters,
                                                        InstrumentationState state) {
        events.add("parse");
        return super.beginParse(parameters, state);
    }

    @Override
    public InstrumentationContext<List<ValidationError>> beginValidation(InstrumentationValidationParameters parameters,
                                                                         InstrumentationState state) {
        events.add("validate");
        return super.beginValidation(parameters, state);
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                            InstrumentationState state) {
        events.add("execute operation");
        operationQueries.add(parameters.getExecutionContext().getExecutionInput().getQuery());
        return super.beginExecuteOperation(parameters, state);
    }

    public List<String> getEvents() {
        return List.copyOf(events);
    }

    public List<String> getOperationQueries() {
        return List.copyOf(operationQueries);
    }
}

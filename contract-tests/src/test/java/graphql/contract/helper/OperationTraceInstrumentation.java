package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.language.Document;
import graphql.schema.DataFetcher;
import graphql.validation.ValidationError;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public final class OperationTraceInstrumentation extends SimplePerformantInstrumentation {
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<Throwable> failures = new CopyOnWriteArrayList<>();
    private final List<String> handled = new CopyOnWriteArrayList<>();
    private final List<Class<?>> fetchers = new CopyOnWriteArrayList<>();
    private final List<InstrumentationFieldParameters> fieldExecutions = new CopyOnWriteArrayList<>();
    private final List<InstrumentationFieldFetchParameters> fetches = new CopyOnWriteArrayList<>();
    private final List<List<Object>> objectPaths = new CopyOnWriteArrayList<>();
    private final InstrumentationState marker = new ResponseMarkerState();
    private final String omittedPhase;
    private final String failingField;

    public OperationTraceInstrumentation(String omittedPhase, String failingField) {
        this.omittedPhase = omittedPhase;
        this.failingField = failingField;
    }

    public OperationTraceInstrumentation() {
        this("", "");
    }

    @Override
    public InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
        return marker;
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters,
                                                                  InstrumentationState state) {
        return start("execution", state);
    }

    @Override
    public InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, InstrumentationState state) {
        return start("parse", state);
    }

    @Override
    public InstrumentationContext<List<ValidationError>> beginValidation(InstrumentationValidationParameters parameters,
                                                                          InstrumentationState state) {
        if ("validation".equals(omittedPhase)) {
            return null;
        }
        return start("validation", state);
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                         InstrumentationState state) {
        return start("execute-operation", state);
    }

    @Override
    public ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters,
                                                                           InstrumentationState state) {
        return recordStart("execution-strategy", state) ? new OperationStrategyTrace(calls) : null;
    }

    @Override
    public ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters,
                                                                   InstrumentationState state) {
        objectPaths.add(parameters.getExecutionStrategyParameters().getPath().toList());
        return recordStart("execute-object", state) ? new OperationObjectTrace(calls) : null;
    }

    @Override
    public InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
        fieldExecutions.add(parameters);
        return start("field-" + parameters.getField().getName(), state);
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> fetcher, InstrumentationFieldFetchParameters parameters,
                                                InstrumentationState state) {
        fetchers.add(fetcher.getClass());
        if (failingField.equals(parameters.getField().getName())) {
            return environment -> {
                throw new IllegalStateException("DF BANG!");
            };
        }
        return fetcher;
    }

    @Override
    public FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                    InstrumentationState state) {
        fetches.add(parameters);
        String field = parameters.getField().getName();
        if (recordStart("fetch-" + field, state)) {
            return new OperationFetchTrace(field, calls, failures, handled);
        }
        return null;
    }

    @Override
    public InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters,
                                                                InstrumentationState state) {
        return start("complete-" + parameters.getField().getName(), state);
    }

    @Override
    public InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters, InstrumentationState state) {
        return start("deferred-field-" + parameters.getField().getName(), state);
    }

    @Override
    public InstrumentationContext<Void> beginReactiveResults(InstrumentationReactiveResultsParameters parameters,
                                                              InstrumentationState state) {
        return start("reactive-results-" + parameters.getResultType().name().toLowerCase(Locale.ROOT), state);
    }

    private <T> InstrumentationContext<T> start(String phase, InstrumentationState state) {
        return recordStart(phase, state) ? new OperationTraceContext<>(phase, calls) : null;
    }

    private boolean recordStart(String phase, InstrumentationState state) {
        assertThat(state).isSameAs(marker);
        calls.add("start:" + phase);
        return !omittedPhase.equals(phase) && !omittedPhase.equals("all");
    }

    public List<String> getCalls() {
        return List.copyOf(calls);
    }

    public List<Class<?>> getFetchers() {
        return List.copyOf(fetchers);
    }

    public List<InstrumentationFieldParameters> getFieldExecutions() {
        return List.copyOf(fieldExecutions);
    }

    public List<InstrumentationFieldFetchParameters> getFetches() {
        return List.copyOf(fetches);
    }

    public List<Throwable> getFailures() {
        return List.copyOf(failures);
    }

    public List<String> getHandled() {
        return List.copyOf(handled);
    }

    public List<List<Object>> getObjectPaths() {
        return List.copyOf(objectPaths);
    }
}

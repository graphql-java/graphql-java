package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.language.Document;
import graphql.validation.ValidationError;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static graphql.execution.instrumentation.SimpleInstrumentationContext.whenCompleted;

@Internal
public final class ValidationCapture extends SimplePerformantInstrumentation {
    private final UnaryOperator<Document> documentTransformation;
    private @Nullable Document document;
    private @Nullable Map<String, Object> rawVariables;
    private @Nullable List<ValidationError> errors;

    public ValidationCapture() {
        this(UnaryOperator.identity());
    }

    public ValidationCapture(UnaryOperator<Document> documentTransformation) {
        this.documentTransformation = documentTransformation;
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables,
                                                                InstrumentationExecutionParameters parameters,
                                                                @Nullable InstrumentationState state) {
        Document transformed = documentTransformation.apply(documentAndVariables.getDocument());
        return documentAndVariables.transform(builder -> builder.document(transformed));
    }

    @Override
    public InstrumentationContext<List<ValidationError>> beginValidation(
            InstrumentationValidationParameters parameters, @Nullable InstrumentationState state) {
        document = parameters.getDocument();
        rawVariables = parameters.getExecutionInput().getVariables();
        return whenCompleted((result, failure) -> errors = result);
    }

    public @Nullable Document getDocument() {
        return document;
    }

    public @Nullable Map<String, Object> getRawVariables() {
        return rawVariables;
    }

    public @Nullable List<ValidationError> getErrors() {
        return errors;
    }
}

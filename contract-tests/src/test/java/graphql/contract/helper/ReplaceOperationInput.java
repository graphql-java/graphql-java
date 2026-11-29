package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.language.Document;

import java.util.Map;

@Internal
public final class ReplaceOperationInput extends SimplePerformantInstrumentation {
    private final Document replacement;
    private final Map<String, Object> variables;
    private DocumentAndVariables original;

    public ReplaceOperationInput(Document replacement, Map<String, Object> variables) {
        this.replacement = replacement;
        this.variables = Map.copyOf(variables);
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables input,
                                                                InstrumentationExecutionParameters parameters,
                                                                InstrumentationState state) {
        original = input;
        return input.transform(builder -> builder.document(replacement).variables(variables));
    }

    public DocumentAndVariables getOriginal() {
        return original;
    }
}

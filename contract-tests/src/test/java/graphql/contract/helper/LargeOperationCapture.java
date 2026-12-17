package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.language.AstTransformer;
import graphql.language.Document;
import graphql.normalized.ExecutableNormalizedOperation;
import org.jspecify.annotations.Nullable;

import static graphql.execution.instrumentation.SimpleInstrumentationContext.noOp;

@Internal
public final class LargeOperationCapture extends SimplePerformantInstrumentation {
    private final boolean retainConditionalSelections;
    private @Nullable Document document;
    private @Nullable ExecutableNormalizedOperation normalized;

    public LargeOperationCapture(boolean retainConditionalSelections) {
        this.retainConditionalSelections = retainConditionalSelections;
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables parsed,
            InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        if (!retainConditionalSelections) {
            return parsed;
        }
        Document structural = (Document) new AstTransformer().transform(parsed.getDocument(), new RetainConditionalSelections());
        return parsed.transform(builder -> builder.document(structural));
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(
            InstrumentationExecuteOperationParameters parameters, @Nullable InstrumentationState state) {
        ExecutionContext context = parameters.getExecutionContext();
        document = context.getDocument();
        if (retainConditionalSelections) {
            normalized = context.getNormalizedQueryTree().get();
        }
        return noOp();
    }

    public @Nullable Document document() {
        return document;
    }

    public @Nullable ExecutableNormalizedOperation normalized() {
        return normalized;
    }
}

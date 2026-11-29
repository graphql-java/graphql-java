package graphql.contract.helper;

import graphql.AssertException;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.execution.ExecutionContext;
import graphql.execution.ValuesResolver;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.language.AstSignature;
import graphql.language.AstSignatureWithInputResult;
import graphql.language.Document;
import graphql.language.NodeUtil;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static graphql.language.AstPrinter.printAst;

@Internal
public final class AstSignatureCapture extends SimplePerformantInstrumentation {
    private final AstSignature signature = new AstSignature();
    private final String kind;
    private final boolean beforeValidation;
    private final List<String> printed = new ArrayList<>();
    private @Nullable AstSignatureWithInputResult inputSignature;
    private @Nullable AssertException signatureError;

    public AstSignatureCapture(String kind, boolean beforeValidation) {
        this.kind = kind;
        this.beforeValidation = beforeValidation;
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables request,
                                                               InstrumentationExecutionParameters parameters,
                                                               @Nullable InstrumentationState state) {
        if (beforeValidation) {
            Document document = request.getDocument();
            capture(document, parameters.getOperation(), parameters.getSchema(), earlyVariables(request, parameters));
        }
        return request;
    }

    private CoercedVariables earlyVariables(DocumentAndVariables request, InstrumentationExecutionParameters parameters) {
        if (request.getVariables().isEmpty()) {
            return CoercedVariables.emptyVariables();
        }
        var input = parameters.getExecutionInput();
        var operation = NodeUtil.getOperation(request.getDocument(), parameters.getOperation()).operationDefinition;
        return ValuesResolver.coerceVariableValues(parameters.getSchema(), operation.getVariableDefinitions(),
                input.getRawVariables(), input.getGraphQLContext(), input.getLocale());
    }

    @Override
    public ExecutionContext instrumentExecutionContext(ExecutionContext context, InstrumentationExecutionParameters parameters,
                                                       @Nullable InstrumentationState state) {
        if (!beforeValidation) {
            capture(context.getDocument(), parameters.getOperation(), context.getGraphQLSchema(), context.getCoercedVariables());
        }
        return context;
    }

    private void capture(Document document, @Nullable String name, GraphQLSchema schema, CoercedVariables variables) {
        try {
            switch (kind) {
                case "signature" -> printed.add(printAst(signature.signatureQuery(document, name)));
                case "privacy" -> printed.add(printAst(signature.privacySafeQuery(document, name)));
                case "both" -> {
                    printed.add(printAst(signature.signatureQuery(document, name)));
                    printed.add(printAst(signature.privacySafeQuery(document, name)));
                }
                case "input" -> {
                    inputSignature = signature.signatureWithInput(document, name, schema, variables);
                    printed.add(printAst(inputSignature.getDocument()));
                }
                default -> throw new IllegalArgumentException("Unknown signature mode " + kind);
            }
        } catch (AssertException exception) {
            signatureError = exception;
        }
    }

    public List<String> getPrinted() {
        return printed;
    }

    public @Nullable AstSignatureWithInputResult getInputSignature() {
        return inputSignature;
    }

    public @Nullable AssertException getSignatureError() {
        return signatureError;
    }
}

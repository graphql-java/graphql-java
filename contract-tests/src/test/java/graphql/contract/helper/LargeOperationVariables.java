package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.OperationDefinition;
import graphql.language.Type;
import graphql.language.TypeName;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Provides deterministic variables for the large schema request fixture. */
@Internal
public final class LargeOperationVariables extends SimplePerformantInstrumentation {

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables parsed,
            InstrumentationExecutionParameters parameters, InstrumentationState state) {
        OperationDefinition operation = parsed.getDocument().getDefinitionsOfType(OperationDefinition.class).get(0);
        Map<String, Object> variables = new LinkedHashMap<>();
        operation.getVariableDefinitions().stream()
                .filter(variable -> variable.getType() instanceof NonNullType && variable.getDefaultValue() == null)
                .forEach(variable -> variables.put(variable.getName(),
                        sample(((NonNullType) variable.getType()).getType(), parameters)));
        return parsed.transform(builder -> builder.variables(variables));
    }

    private static Object sample(Type<?> type, InstrumentationExecutionParameters parameters) {
        if (type instanceof ListType) {
            return List.of();
        }
        return ValidationFixtureWiring.sampleInput(parameters.getSchema().getType(((TypeName) type).getName()), "example");
    }
}

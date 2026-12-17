package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.Nullable;

import java.util.function.UnaryOperator;

@Internal
public final class SchemaTransformationCapture extends SimplePerformantInstrumentation {
    private final UnaryOperator<GraphQLSchema> transformation;
    private GraphQLSchema transformed;

    public SchemaTransformationCapture(UnaryOperator<GraphQLSchema> transformation) {
        this.transformation = transformation;
    }

    @Override
    public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters,
                                           @Nullable InstrumentationState state) {
        transformed = transformation.apply(schema);
        return transformed;
    }

    public GraphQLSchema getTransformed() {
        return transformed;
    }
}

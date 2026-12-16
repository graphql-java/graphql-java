package graphql.execution.instrumentation.parameters;

import graphql.ExecutionInput;
import graphql.GraphQLContext;
import graphql.PublicApi;
import graphql.execution.instrumentation.Instrumentation;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Parameters sent to {@link Instrumentation} methods
 */
@NullMarked
@PublicApi
public class InstrumentationExecutionParameters {
    private final ExecutionInput executionInput;
    private final GraphQLSchema schema;

    public InstrumentationExecutionParameters(ExecutionInput executionInput, GraphQLSchema schema) {
        this.executionInput = executionInput;
        this.schema = schema;
    }


    public ExecutionInput getExecutionInput() {
        return executionInput;
    }

    public String getQuery() {
        return executionInput.getQuery();
    }

    @Nullable
    public String getOperation() {
        return executionInput.getOperationName();
    }

    /**
     * @param <T> for two
     *
     * @return the legacy context
     *
     * @deprecated use {@link #getGraphQLContext()} instead
     */
    @Deprecated(since = "2021-07-05")
    @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
    public @Nullable <T> T getContext() {
        return (T) executionInput.getContext();
    }

    public GraphQLContext getGraphQLContext() {
        return executionInput.getGraphQLContext();
    }

    public Map<String, Object> getVariables() {
        return executionInput.getVariables();
    }


    public GraphQLSchema getSchema() {
        return this.schema;
    }
}

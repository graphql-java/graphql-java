package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStrategy;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;

@Internal
public final class ReplaceQueryStrategyInstrumentation extends SimplePerformantInstrumentation {

    private final ExecutionStrategy strategy;

    public ReplaceQueryStrategyInstrumentation(ExecutionStrategy strategy) {
        this.strategy = strategy;
    }

    @Override
    public ExecutionContext instrumentExecutionContext(ExecutionContext context, InstrumentationExecutionParameters parameters,
                                                        InstrumentationState state) {
        return context.transform(builder -> builder.queryStrategy(strategy));
    }
}

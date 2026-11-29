package graphql.contract.helper;

import graphql.ExecutionInput;
import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import org.dataloader.DataLoaderRegistry;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public final class ReplaceDataLoaderRegistry extends SimplePerformantInstrumentation {
    private final DataLoaderRegistry initial;
    private final DataLoaderRegistry replacement;

    public ReplaceDataLoaderRegistry(DataLoaderRegistry initial, DataLoaderRegistry replacement) {
        this.initial = initial;
        this.replacement = replacement;
    }

    @Override
    public ExecutionInput instrumentExecutionInput(ExecutionInput input, InstrumentationExecutionParameters parameters,
                                                   InstrumentationState state) {
        assertThat(input.getDataLoaderRegistry()).isSameAs(initial);
        return input.transform(builder -> builder.dataLoaderRegistry(replacement));
    }
}

package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class FailDispatchCompletion extends SimplePerformantInstrumentation implements ExecuteObjectInstrumentationContext {
    private final boolean object;
    private final RuntimeException failure;
    private final AtomicInteger callbacks = new AtomicInteger();
    private ExecutionContext context;

    public FailDispatchCompletion(boolean object, RuntimeException failure) {
        this.object = object;
        this.failure = failure;
    }

    public int getFailureCallbacks() {
        return callbacks.get();
    }

    public int getCompletionCount(int pathLevel) throws ReflectiveOperationException {
        var dispatcher = context.getDataLoaderDispatcherStrategy();
        var initialStack = dispatcher.getClass().getDeclaredField("initialCallStack");
        initialStack.setAccessible(true);
        var stack = initialStack.get(dispatcher);
        var levelGetter = stack.getClass().getDeclaredMethod("get", int.class);
        levelGetter.setAccessible(true);
        var pathState = levelGetter.invoke(stack, pathLevel);
        var count = pathState.getClass().getDeclaredField("happenedCompletionFinishedCount");
        count.setAccessible(true);
        return count.getInt(pathState);
    }

    @Override
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(
            InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
        context = parameters.getExecutionContext();
        if (object) {
            return null;
        }
        return new DispatchFailureCallback(this::fail, callbacks::incrementAndGet);
    }

    @Override
    public @Nullable ExecuteObjectInstrumentationContext beginExecuteObject(
            InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
        return object ? this : null;
    }

    @Override
    public void onDispatched() {
    }

    @Override
    public void onCompleted(@Nullable Map<String, @Nullable Object> result, @Nullable Throwable throwable) {
    }

    @Override
    public void onFieldValuesInfo(List<FieldValueInfo> values) {
        fail();
    }

    @Override
    public void onFieldValuesException() {
        callbacks.incrementAndGet();
    }

    private void fail() {
        throw failure;
    }
}

package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class AsyncResponseStateInstrumentation extends ResponseStateInstrumentation {
    private final CompletableFuture<Void> release;
    private final AtomicInteger calls = new AtomicInteger();

    public AsyncResponseStateInstrumentation(String extensionName, CompletableFuture<Void> release) {
        super(extensionName);
        this.release = release;
    }

    @Override
    public CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
        calls.incrementAndGet();
        return release.thenApply(ignored -> createState(parameters));
    }

    public int getStateCreations() {
        return calls.get();
    }
}

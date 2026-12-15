package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/** A pending fetch can produce a pending child value. Per-level dispatch must separate those two events. */
@Internal
@NullMarked
public final class PlannedFetch {
    private final CompletableFuture<@Nullable Object> completion;

    public PlannedFetch(CompletableFuture<@Nullable Object> completion) {
        this.completion = completion;
    }

    public CompletableFuture<@Nullable Object> completion() {
        return completion;
    }
}

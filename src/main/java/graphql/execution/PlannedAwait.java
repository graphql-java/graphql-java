package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import static graphql.Assert.assertNotNull;

/**
 * Created only at the first pending slot. Distinct callbacks replace distinct slots in a fixed-size
 * buffer. The last atomic decrement publishes all writes, even if callbacks ran during registration.
 */
@Internal
@NullMarked
public final class PlannedAwait {
    private final List<@Nullable Object> slots;
    private @Nullable BiConsumer<List<@Nullable Object>, @Nullable Throwable> action;
    private final AtomicInteger remaining = new AtomicInteger(1);
    private int firstFailure = Integer.MAX_VALUE;
    private @Nullable Throwable failure;

    private PlannedAwait(List<@Nullable Object> slots) {
        this.slots = slots;
    }

    /** The caller installs the continuation only when a pending slot was found. */
    public static @Nullable PlannedAwait collect(List<@Nullable Object> slots, boolean fetchPhase) {
        PlannedAwait pending = null;
        for (int i = 0; i < slots.size(); i++) {
            CompletableFuture<?> future = future(slots.get(i), fetchPhase);
            if (future != null) {
                pending = register(pending, slots, i, future);
            }
        }
        return pending;
    }

    private static @Nullable CompletableFuture<?> future(@Nullable Object value, boolean fetchPhase) {
        if (fetchPhase) {
            return value instanceof PlannedFetch fetch ? fetch.completion() : null;
        }
        return value instanceof CompletableFuture<?> pending ? pending : null;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private static PlannedAwait register(@Nullable PlannedAwait existing, List<@Nullable Object> slots, int index, CompletableFuture<?> future) {
        PlannedAwait pending = existing == null ? new PlannedAwait(slots) : existing;
        pending.remaining.incrementAndGet();
        future.whenComplete((value, error) -> pending.completed(index, value, error));
        return pending;
    }

    // Publish the action before decrementing the registration barrier. The last decrement
    // observes both the action and all values, whether callbacks raced or completed inline.
    public void whenReady(BiConsumer<List<@Nullable Object>, @Nullable Throwable> action) {
        this.action = action;
        release();
    }

    private void completed(int index, @Nullable Object value, @Nullable Throwable error) {
        if (error != null) {
            failed(index, error);
        } else {
            slots.set(index, value);
        }
        release();
    }

    // CompletableFuture.allOf reports the first failed slot in response order, independent of timing.
    private synchronized void failed(int index, Throwable error) {
        if (index < firstFailure) {
            firstFailure = index;
            failure = error;
        }
    }

    private void release() {
        if (remaining.decrementAndGet() != 0) {
            return;
        }
        assertNotNull(action).accept(slots, failure);
    }
}

package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/** A budget shared by every projection of one cached operation, including concrete runtime types. */
@Internal
@NullMarked
public final class PlannedCompilation {
    private static final Semaphore CAPACITY = new Semaphore(4);
    private static final int MAX_READERS = 8;
    private final AtomicInteger submitted = new AtomicInteger();
    private volatile boolean reusable;

    public void enable() {
        reusable = true;
    }

    public boolean isEnabled() {
        return reusable && submitted.get() < MAX_READERS;
    }

    public boolean submit(PlannedProjection projection) {
        if (!isEnabled() || !CAPACITY.tryAcquire()) {
            return false;
        }
        if (submitted.incrementAndGet() > MAX_READERS) {
            CAPACITY.release();
            return false;
        }
        try {
            ForkJoinPool.commonPool().execute(() -> compile(projection));
            return true;
        } catch (RejectedExecutionException | SecurityException e) {
            CAPACITY.release();
            return false;
        }
    }

    private static void compile(PlannedProjection projection) {
        try {
            projection.compile();
        } finally {
            CAPACITY.release();
        }
    }
}

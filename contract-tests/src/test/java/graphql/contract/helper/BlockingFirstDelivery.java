package graphql.contract.helper;

import graphql.Internal;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class BlockingFirstDelivery<T> implements Subscriber<T> {
    private final OperationEventSubscriber<T> delegate = new OperationEventSubscriber<>(Long.MAX_VALUE);
    private final CountDownLatch firstEntered = new CountDownLatch(1);
    private final CountDownLatch releaseFirst = new CountDownLatch(1);
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger maximumActive = new AtomicInteger();
    private final AtomicBoolean first = new AtomicBoolean(true);

    @Override
    public void onSubscribe(Subscription subscription) {
        delegate.onSubscribe(subscription);
    }

    @Override
    public void onNext(T event) {
        maximumActive.accumulateAndGet(active.incrementAndGet(), Math::max);
        try {
            if (first.compareAndSet(true, false)) {
                firstEntered.countDown();
                awaitRelease();
            }
            delegate.onNext(event);
        } finally {
            active.decrementAndGet();
        }
    }

    @Override
    public void onError(Throwable failure) {
        delegate.onError(failure);
    }

    @Override
    public void onComplete() {
        delegate.onComplete();
    }

    public boolean firstEntered() throws InterruptedException {
        return firstEntered.await(5, TimeUnit.SECONDS);
    }

    public void releaseFirst() {
        releaseFirst.countDown();
    }

    public int maximumActive() {
        return maximumActive.get();
    }

    public List<T> values() {
        return delegate.getValues();
    }

    public Throwable awaitTermination() {
        return delegate.awaitTermination();
    }

    private void awaitRelease() {
        try {
            if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("First delivery was never released");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("First delivery was interrupted", failure);
        }
    }
}

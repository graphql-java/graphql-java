package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.reactive.CompletionStageSubscriber;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

@Internal
public final class ManualSubscriptionEvents<T> implements Publisher<T>, Subscription {
    private final AtomicLong requests = new AtomicLong();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile @Nullable Subscriber<? super T> subscriber;

    @Override
    public void subscribe(Subscriber<? super T> subscriber) {
        if (this.subscriber != null) {
            throw new IllegalStateException("Expected a single subscription");
        }
        this.subscriber = subscriber;
        subscriber.onSubscribe(this);
    }

    @Override
    public void request(long amount) {
        requests.set(amount);
    }

    @Override
    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void emit(T event) {
        if (cancelled.get() || requests.get() <= 0) {
            throw new IllegalStateException("Expected demand on an active subscription");
        }
        connected().onNext(event);
    }

    public void complete() {
        connected().onComplete();
    }

    public void fail(RuntimeException failure) {
        connected().onError(failure);
    }

    public List<CompletableFuture<?>> pendingMappings() throws ReflectiveOperationException {
        return pendingQueue().stream().<CompletableFuture<?>>map(CompletionStage::toCompletableFuture).toList();
    }

    public boolean hasTerminated() throws ReflectiveOperationException {
        return ((AtomicBoolean) stateField("isTerminal").get(connected())).get();
    }

    public void failFirstMappingWithoutInvokingItsCallback(Throwable failure) throws ReflectiveOperationException {
        var queue = pendingQueue();
        if (queue.size() != 1) {
            throw new IllegalStateException("Expected exactly one pending event before inducing the queue drain");
        }
        queue.remove();
        // Model a stage whose failure is visible to join() before its own completion callback runs.
        queue.add(CompletableFuture.failedFuture(failure));
    }

    private Subscriber<? super T> connected() {
        var current = subscriber;
        if (current == null) {
            throw new IllegalStateException("Expected the operation to subscribe to its source");
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private Queue<CompletionStage<?>> pendingQueue() throws ReflectiveOperationException {
        return (Queue<CompletionStage<?>>) stateField("inFlightDataQ").get(connected());
    }

    private static Field stateField(String name) throws NoSuchFieldException {
        var field = CompletionStageSubscriber.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}

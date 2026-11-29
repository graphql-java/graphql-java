package graphql.contract.helper;

import graphql.Internal;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Internal
public final class CollectingSubscriber<T> implements Subscriber<T> {
    private final List<T> items = new ArrayList<>();
    private final CompletableFuture<List<T>> completed = new CompletableFuture<>();

    public static <T> List<T> collect(Publisher<T> publisher) {
        CollectingSubscriber<T> subscriber = new CollectingSubscriber<>();
        publisher.subscribe(subscriber);
        return subscriber.awaitItems();
    }

    public List<T> awaitItems() {
        return completed.orTimeout(5, TimeUnit.SECONDS).join();
    }

    @Override
    public void onSubscribe(Subscription subscription) {
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(T item) {
        items.add(item);
    }

    @Override
    public void onError(Throwable throwable) {
        completed.completeExceptionally(throwable);
    }

    @Override
    public void onComplete() {
        completed.complete(List.copyOf(items));
    }
}

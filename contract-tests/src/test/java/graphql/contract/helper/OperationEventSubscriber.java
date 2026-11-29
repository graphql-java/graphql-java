package graphql.contract.helper;

import graphql.Internal;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

@Internal
public final class OperationEventSubscriber<T> implements Subscriber<T> {

    private final long demand;
    private final List<T> values = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Throwable> termination = new CompletableFuture<>();
    private Subscription subscription;

    public OperationEventSubscriber(long demand) {
        this.demand = demand;
    }

    @Override
    public void onSubscribe(Subscription subscription) {
        this.subscription = subscription;
        subscription.request(demand);
    }

    public void requestMore(long additionalDemand) {
        subscription.request(additionalDemand);
    }

    public void cancel() {
        subscription.cancel();
    }

    @Override
    public void onNext(T item) {
        values.add(item);
    }

    @Override
    public void onError(Throwable error) {
        termination.complete(error);
    }

    @Override
    public void onComplete() {
        termination.complete(null);
    }

    public List<T> getValues() {
        return List.copyOf(values);
    }

    public Throwable awaitTermination() {
        return termination.orTimeout(5, TimeUnit.SECONDS).join();
    }
}

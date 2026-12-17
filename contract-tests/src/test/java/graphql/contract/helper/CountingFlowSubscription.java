package graphql.contract.helper;

import graphql.Internal;

import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class CountingFlowSubscription<T> implements Flow.Subscription {

    private final Flow.Subscriber<? super T> subscriber;
    private final List<T> values;
    private final AtomicInteger emitted;
    private final AtomicInteger cancellations;
    private int index;
    private boolean ended;

    public CountingFlowSubscription(Flow.Subscriber<? super T> subscriber, List<T> values,
                                    AtomicInteger emitted, AtomicInteger cancellations) {
        this.subscriber = subscriber;
        this.values = values;
        this.emitted = emitted;
        this.cancellations = cancellations;
    }

    @Override
    public synchronized void request(long demand) {
        long remaining = demand;
        while (!ended && index < values.size() && remaining > 0) {
            emitted.incrementAndGet();
            T value = values.get(index++);
            remaining--;
            subscriber.onNext(value);
        }
        if (!ended && index == values.size()) {
            ended = true;
            subscriber.onComplete();
        }
    }

    @Override
    public synchronized void cancel() {
        if (!ended) {
            ended = true;
            cancellations.incrementAndGet();
        }
    }
}

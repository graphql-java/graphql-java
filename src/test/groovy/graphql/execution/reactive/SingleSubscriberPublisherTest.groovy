package graphql.execution.reactive

import io.reactivex.subscribers.TestSubscriber
import org.awaitility.Awaitility
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicBoolean

class SingleSubscriberPublisherTest extends Specification {

    class AppendingSubscriber implements Subscriber<String> {
        Subscription subscription
        String result = ""
        AtomicBoolean done = new AtomicBoolean()

        @Override
        void onSubscribe(Subscription s) {
            subscription = s
            s.request(Integer.MAX_VALUE)
        }

        @Override
        void onNext(String s) {
            result = result + s
        }

        @Override
        void onError(Throwable t) {
            assertState(t)
            done.set(true)
        }

        @Override
        void onComplete() {
            assertState(null)
            done.set(true)
        }

        void assertState(Throwable t) {
        }

        boolean await() {
            Awaitility.await().untilTrue(done)
            return true
        }

    }

    def "completion waits for buffered data but requires no additional demand"() {
        given:
        def publisher = new SingleSubscriberPublisher<String>()
        def subscriber = new TestSubscriber<String>(1)
        publisher.subscribe(subscriber)

        when:
        publisher.offer("first")
        publisher.offer("second")
        publisher.noMoreData()

        then:
        subscriber.assertValues("first").assertNotComplete()

        when:
        subscriber.request(1)

        then:
        subscriber.assertResult("first", "second")
    }

    def "errors are delivered when demand is exhausted"() {
        given:
        def publisher = new SingleSubscriberPublisher<String>()
        def subscriber = new TestSubscriber<String>(1)
        def error = new RuntimeException("Bang")
        publisher.subscribe(subscriber)

        when:
        publisher.offer("first")
        publisher.offerError(error)

        then:
        subscriber.assertValue("first").assertError(error)
    }

    def "an empty publisher completes on subscription without demand"() {
        given:
        def publisher = new SingleSubscriberPublisher<String>()
        publisher.noMoreData()
        def subscriber = new TestSubscriber<String>(0)

        when:
        publisher.subscribe(subscriber)

        then:
        subscriber.assertResult()
    }

    def "an invalid request from onSubscribe takes precedence over a terminal signal"() {
        given:
        SingleSubscriberPublisher<String> publisher
        publisher = new SingleSubscriberPublisher<>({ signal(publisher) })
        def subscriber = Mock(Subscriber)

        when:
        publisher.subscribe(subscriber)

        then:
        1 * subscriber.onSubscribe(_) >> { Subscription subscription -> subscription.request(0) }
        1 * subscriber.onError(_ as IllegalArgumentException)
        0 * subscriber.onError(_)
        0 * subscriber.onComplete()

        where:
        signal << [{ it.noMoreData() }, { it.offerError(new RuntimeException("Bang")) }]
    }

    def "basic data is offered out"() {
        given:
        SingleSubscriberPublisher<String> publisher = new SingleSubscriberPublisher<>()
        when:
        publisher.offer("Mary")
        publisher.offer("Had")
        publisher.offer("A")
        publisher.offer("Little")
        publisher.offer("Lamb")
        publisher.noMoreData()

        def subscriber = new AppendingSubscriber() {
            @Override
            void assertState(Throwable t) {
                assert t == null
                assert result == "MaryHadALittleLamb"
            }
        }
        publisher.subscribe(subscriber)

        then:
        subscriber.await()
    }
}

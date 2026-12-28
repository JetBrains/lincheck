package hunt;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.L_Result;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Sinks;

/**
 * Sinks.many().unicast().onBackpressureError() with a subscriber that has unbounded demand.
 * One thread emits an element while the subscriber cancels.
 * Documented outcomes: OK (emitted before the cancellation) or FAIL_CANCELLED.
 */
@JCStressTest
@Outcome(id = "OK", expect = Expect.ACCEPTABLE, desc = "emitted before the cancellation")
@Outcome(id = "FAIL_CANCELLED", expect = Expect.ACCEPTABLE, desc = "cancelled first")
@Outcome(id = "NullPointerException", expect = Expect.ACCEPTABLE_INTERESTING, desc = "tryEmitNext threw a NullPointerException")
@State
public class ReactorUnicastCancelNpe {
    static final class Sub implements CoreSubscriber<Integer> {
        volatile Subscription subscription;

        @Override public void onSubscribe(Subscription s) { subscription = s; s.request(Long.MAX_VALUE); }
        @Override public void onNext(Integer t) { }
        @Override public void onError(Throwable t) { }
        @Override public void onComplete() { }
    }

    private final Sinks.Many<Integer> sink = Sinks.many().unicast().onBackpressureError();
    private final Sub subscriber = new Sub();
    { sink.asFlux().subscribe(subscriber); }

    @Actor
    public void emitter(L_Result r) {
        try {
            r.r1 = sink.tryEmitNext(1).name();
        } catch (NullPointerException e) {
            r.r1 = "NullPointerException";
        }
    }

    @Actor
    public void canceller() {
        subscriber.subscription.cancel();
    }
}

package reactor.util.concurrent;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * reactor.util.concurrent.SpscArrayQueue with capacity 2 (package-private constructor; the public factory
 * Queues.get(n) builds the same class with a capacity of at least 8) holding one element.
 * Consumer: poll(); poll().  Producer: offer(); offer().
 * r1 = "the second poll saw an empty queue", r2 = "the second offer saw a full queue".
 * Both true has no sequential explanation: the second poll can only be empty before the producer's first offer,
 * and then the second offer finds one element in a queue of two.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class ReactorSpscOfferFullCap2 {
    private final SpscArrayQueue<Integer> q = new SpscArrayQueue<>(2);
    { q.offer(0); }

    @Actor
    public void consumer(ZZ_Result r) {
        q.poll();
        r.r1 = q.poll() == null;
    }

    @Actor
    public void producer(ZZ_Result r) {
        q.offer(1);
        r.r2 = !q.offer(2);
    }
}

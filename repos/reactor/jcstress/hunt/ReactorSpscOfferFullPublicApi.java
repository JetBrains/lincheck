package hunt;

import java.util.Queue;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;
import reactor.util.concurrent.Queues;

/**
 * The bounded SPSC queue of Queues.get(8) (reactor.util.concurrent.SpscArrayQueue, capacity 8) holding 7 elements.
 * Consumer: 8 x poll() (the 7 elements, then one more).  Producer: offer(); offer().
 * r1 = "the 8th poll saw an empty queue", r2 = "the second offer saw a full queue".
 * Both true has no sequential explanation: the 8th poll can only be empty before the producer's first offer,
 * i.e. after the 7 elements are gone, and then the second offer finds one element in a queue of eight.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class ReactorSpscOfferFullPublicApi {
    private final Queue<Integer> q = Queues.<Integer>get(8).get();
    { for (int i = 0; i < 7; i++) q.offer(i); }

    @Actor
    public void consumer(ZZ_Result r) {
        for (int i = 0; i < 7; i++) q.poll();
        r.r1 = q.poll() == null;
    }

    @Actor
    public void producer(ZZ_Result r) {
        q.offer(7);
        r.r2 = !q.offer(8);
    }
}

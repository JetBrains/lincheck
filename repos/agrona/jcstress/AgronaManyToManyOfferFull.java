package hunt;

import org.agrona.concurrent.ManyToManyConcurrentArrayQueue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * ManyToManyConcurrentArrayQueue(capacity 2) holding one element.
 * Consumer: poll(); poll().  Producer: offer(); offer().
 * r1 = "second poll saw an empty queue", r2 = "second offer saw a full queue".
 * Both true has no sequential explanation: the queue cannot be empty for a poll that follows a completed poll
 * and full for an offer that follows a completed offer of the same two-operation threads.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class AgronaManyToManyOfferFull {
    private final ManyToManyConcurrentArrayQueue<Integer> q = new ManyToManyConcurrentArrayQueue<>(2);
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

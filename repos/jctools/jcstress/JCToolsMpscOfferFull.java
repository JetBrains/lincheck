package hunt;

import org.jctools.queues.MpscArrayQueue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * MpscArrayQueue(capacity 2) holding one element.
 * Consumer: poll(); poll().  Producer: offer(); offer().
 * r1 = "second poll saw an empty queue", r2 = "second offer saw a full queue".
 * Both true has no sequential explanation: empty and full cannot both be observed
 * by operations that each follow a completed operation of the other kind.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class JCToolsMpscOfferFull {
    private final MpscArrayQueue<Integer> q = new MpscArrayQueue<>(2);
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

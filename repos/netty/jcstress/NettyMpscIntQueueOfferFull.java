package hunt;

import io.netty.util.concurrent.MpscIntQueue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * MpscIntQueue of capacity 2 ("empty" value -1) holding one element.
 * Consumer: poll(); poll().  Producer: offer(); offer().
 * r1 = "second poll saw an empty queue", r2 = "second offer saw a full queue".
 * Both true has no sequential explanation: empty and full cannot both be observed
 * by operations that each follow a completed operation of the other kind.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==empty and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class NettyMpscIntQueueOfferFull {
    private final MpscIntQueue q = MpscIntQueue.create(2, -1);
    { q.offer(1); }

    @Actor
    public void consumer(ZZ_Result r) {
        q.poll();
        r.r1 = q.poll() == -1;
    }

    @Actor
    public void producer(ZZ_Result r) {
        q.offer(2);
        r.r2 = !q.offer(3);
    }
}

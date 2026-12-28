package hunt;

import org.jctools.queues.MpmcArrayQueue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.Z_Result;

/**
 * MpmcArrayQueue(capacity 2) holding two elements; one thread polls once, another peeks.
 * The queue is never empty, so peek() must not return null.
 */
@JCStressTest
@Outcome(id = "true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "peek()==null on a non-empty queue")
@Outcome(id = "false", expect = Expect.ACCEPTABLE, desc = "peek() saw an element")
@State
public class JCToolsMpmcPeekNull {
    private final MpmcArrayQueue<Integer> q = new MpmcArrayQueue<>(2);
    { q.offer(0); q.offer(1); }

    @Actor
    public void poller() { q.poll(); }

    @Actor
    public void peeker(Z_Result r) { r.r1 = q.peek() == null; }
}

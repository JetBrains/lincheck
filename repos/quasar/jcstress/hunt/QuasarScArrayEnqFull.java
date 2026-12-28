package hunt;

import co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Lead verification of the quasar candidate F3 on real hardware.
 * SingleConsumerArrayObjectQueue(capacity 2) holding one element.
 * Consumer: poll(); poll().  Producer: enq(1); enq(2).
 * r1 = "second poll saw an empty queue", r2 = "second enq saw a full queue".
 * Both true has no sequential explanation: the empty poll puts both enqueues after the first poll,
 * so the second enq finds one element in a queue of capacity 2.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and enq()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class QuasarScArrayEnqFull {
    private final SingleConsumerArrayObjectQueue<Integer> q = new SingleConsumerArrayObjectQueue<>(2);
    { q.enq(0); }

    @Actor
    public void consumer(ZZ_Result r) {
        q.poll();
        r.r1 = q.poll() == null;
    }

    @Actor
    public void producer(ZZ_Result r) {
        q.enq(1);
        r.r2 = !q.enq(2);
    }
}

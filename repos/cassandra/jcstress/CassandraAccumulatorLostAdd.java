package hunt;

import org.apache.cassandra.utils.concurrent.Accumulator;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.I_Result;

/**
 * Three threads add one item each to an Accumulator; the arbiter reads size() after all adds have returned.
 * add() documents that an item "will be visible once all concurrent adds complete", so size() must be 3.
 * A smaller size means an add was lost: its plain store to the slot was missed by the thread that advanced
 * presentCount past the previous slot, and the adder itself gave up after a *failed* compareAndSet.
 */
@JCStressTest
@Outcome(id = "3", expect = Expect.ACCEPTABLE, desc = "all three items visible")
@Outcome(expect = Expect.ACCEPTABLE_INTERESTING, desc = "size() below 3 after all adds completed: an add is lost")
@State
public class CassandraAccumulatorLostAdd {
    private final Accumulator<Integer> acc = new Accumulator<>(4);

    @Actor public void adder1() { acc.add(1); }
    @Actor public void adder2() { acc.add(2); }
    @Actor public void adder3() { acc.add(3); }

    @Arbiter public void size(I_Result r) { r.r1 = acc.size(); }
}

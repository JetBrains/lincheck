package hunt;

import org.apache.cassandra.utils.concurrent.Accumulator;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.Z_Result;

/**
 * Two threads add one item each while a third calls get(0).
 * get(0) either throws IndexOutOfBoundsException (nothing visible yet) or returns an added item; never null.
 */
@JCStressTest
@Outcome(id = "false", expect = Expect.ACCEPTABLE, desc = "get(0) threw or returned an item")
@Outcome(id = "true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "get(0) returned null for an index below size()")
@State
public class CassandraAccumulatorNullElement {
    private final Accumulator<Integer> acc = new Accumulator<>(4);

    @Actor public void adder1() { acc.add(1); }
    @Actor public void adder2() { acc.add(2); }

    @Actor public void reader(Z_Result r) {
        try {
            r.r1 = acc.get(0) == null;
        } catch (IndexOutOfBoundsException e) {
            r.r1 = false;
        }
    }
}

package hunt;

import com.github.benmanes.caffeine.cache.WriteBufferAccess;
import java.util.Queue;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Caffeine's MpscGrowableArrayQueue(initial 2, maximum 4) holding three elements
 * (the scenario of FindingMpscGrowableOfferFullTest).
 * Consumer: poll() four times.  Producer: offer(); offer().
 * r1 = "the fourth poll saw an empty queue", r2 = "the second offer saw a full queue".
 * Both true has no sequential explanation: if the fourth poll found the queue empty, both offers follow it,
 * and the second offer finds a single element in a queue of capacity 4.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll()==null and offer()==false: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class CaffeineMpscGrowableOfferFull {
    private final Queue<Integer> q = WriteBufferAccess.newQueue(2, 4);
    { q.offer(1); q.offer(2); q.offer(3); }

    @Actor
    public void consumer(ZZ_Result r) {
        q.poll();
        q.poll();
        q.poll();
        r.r1 = q.poll() == null;
    }

    @Actor
    public void producer(ZZ_Result r) {
        q.offer(4);
        r.r2 = !q.offer(5);
    }
}

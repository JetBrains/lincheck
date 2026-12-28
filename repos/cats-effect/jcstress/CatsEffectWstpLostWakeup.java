package hunt;

import cats.effect.unsafe.LocalQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * DRAFT for the lead: written in scout mode, NOT compiled and NOT run (see RESULT.md, F1).
 *
 * cats-effect 3.7.1, the wake-up protocol of WorkStealingThreadPool around the real LocalQueue.
 * `state` stands for the private WorkStealingThreadPool.state of a two-worker pool:
 * 16 high bits = unparked workers (2), 16 low bits = searching workers (1, the worker about to park).
 *
 * submitter: WorkerThread.schedule = LocalQueue.enqueue (tail published with lazySet), then
 *            WorkStealingThreadPool.notifyShouldWakeup = state.get().
 *            r1 = "a parked worker must be woken".
 * parker:    WorkStealingThreadPool.transitionWorkerToParkedWhenSearching = state.getAndAdd(-DeltaSearching),
 *            then, being the last searcher, notifyIfWorkPending = LocalQueue.nonEmpty().
 *            r2 = "the parking worker saw the fiber".
 * Both false is the lost wakeup: nobody is notified and the fiber stays in the submitter's queue.
 */
@JCStressTest
@Outcome(id = "false, false", expect = Expect.ACCEPTABLE_INTERESTING, desc = "lost wakeup: no notification and the parking worker saw an empty queue")
@Outcome(expect = Expect.ACCEPTABLE, desc = "one of the two saw the other")
@State
public class CatsEffectWstpLostWakeup {
    private static final Runnable FIBER = new Runnable() {
        @Override public void run() {}
    };

    private final LocalQueue queue = new LocalQueue();
    private final AtomicInteger state = new AtomicInteger((2 << 16) | 1);

    @Actor
    public void submitter(ZZ_Result r) {
        queue.enqueue(FIBER, null, null);
        int st = state.get();
        r.r1 = (st & 0xFFFF) == 0 && (st >>> 16) < 2;
    }

    @Actor
    public void parker(ZZ_Result r) {
        int prev = state.getAndAdd(-((1 << 16) | 1));
        r.r2 = (prev & 0xFFFF) == 1 && queue.nonEmpty();
    }
}

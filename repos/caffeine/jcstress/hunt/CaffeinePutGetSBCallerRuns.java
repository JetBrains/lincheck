package hunt;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.concurrent.atomic.AtomicInteger;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Lead verification of the Caffeine finding F1 in a documented configuration: the executor is
 * Runnable::run (maintenance runs on the calling thread), nothing is dropped.
 * Each thread inserts its own key, waits until both inserts (and their maintenance) are complete,
 * overwrites its own key and then reads the other thread's key.
 * The two inserts are serialized so that each entry is first locked by the thread that inserted it
 * (maintenance of one insert never processes the other thread's entry).
 * r1 = "thread 1 did not see the final value of key 2", r2 = "thread 2 did not see the final value of key 1".
 * Both true has no sequential explanation: one of the two overwrites completes before the other thread's read begins.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "both reads miss the other thread's completed put: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class CaffeinePutGetSBCallerRuns {
    private static final Object INSERTS = new Object();

    private final Cache<Integer, Integer> cache =
        Caffeine.newBuilder().maximumSize(100).executor(Runnable::run).build();
    private final AtomicInteger inserted = new AtomicInteger();

    @Actor
    public void actor1(ZZ_Result r) {
        synchronized (INSERTS) { cache.put(1, 1); }
        inserted.incrementAndGet();
        while (inserted.get() < 2) Thread.onSpinWait();
        cache.put(1, 2);
        Integer other = cache.getIfPresent(2);
        r.r1 = other == null || other != 2;
    }

    @Actor
    public void actor2(ZZ_Result r) {
        synchronized (INSERTS) { cache.put(2, 1); }
        inserted.incrementAndGet();
        while (inserted.get() < 2) Thread.onSpinWait();
        cache.put(2, 2);
        Integer other = cache.getIfPresent(1);
        r.r2 = other == null || other != 2;
    }
}

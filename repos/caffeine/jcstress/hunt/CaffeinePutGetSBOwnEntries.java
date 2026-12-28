package hunt;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * The same store-buffering shape as CaffeinePutGetSB, arranged so that every entry is only ever locked by
 * the thread that writes it: each thread inserts its own key, overwrites it, and then reads the other key.
 * The maintenance task is dropped by the executor (nothing here depends on the eviction policy), because
 * maintenance locks the entries it processes on whichever thread runs it.
 * With biased locking (the default up to JDK 14, -XX:+UseBiasedLocking on JDK 15-17) leaving a monitor that
 * is biased to the current thread executes no atomic instruction, so on x86 nothing drains the store buffer
 * between the value store of put() and the value load of the following getIfPresent().
 * r1 = "thread 1 did not see the final value of key 2", r2 = "thread 2 did not see the final value of key 1".
 * Both true has no sequential explanation.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "both reads miss the other thread's completed put: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class CaffeinePutGetSBOwnEntries {
    private final Cache<Integer, Integer> cache =
        Caffeine.newBuilder().maximumSize(100).executor(task -> { }).build();

    @Actor
    public void actor1(ZZ_Result r) {
        cache.put(1, 1);
        cache.put(1, 2);
        Integer other = cache.getIfPresent(2);
        r.r1 = other == null || other != 2;
    }

    @Actor
    public void actor2(ZZ_Result r) {
        cache.put(2, 1);
        cache.put(2, 2);
        Integer other = cache.getIfPresent(1);
        r.r2 = other == null || other != 2;
    }
}

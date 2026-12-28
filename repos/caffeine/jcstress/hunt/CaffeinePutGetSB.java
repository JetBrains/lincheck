package hunt;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * A size-bounded Caffeine cache holding keys 1 and 2 (the scenario of FindingBoundedCacheStoreBufferingTest).
 * Each thread replaces the value of its own key and then reads the other key.
 * r1 = "thread 1 still saw the old value of key 2", r2 = "thread 2 still saw the old value of key 1".
 * Both true has no sequential explanation: one of the reads follows the other thread's completed put.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "both reads miss the other thread's completed put: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class CaffeinePutGetSB {
    private final Cache<Integer, Integer> cache =
        Caffeine.newBuilder().maximumSize(100).executor(Runnable::run).build();
    { cache.put(1, 1); cache.put(2, 1); }

    @Actor
    public void actor1(ZZ_Result r) {
        cache.put(1, 2);
        r.r1 = cache.getIfPresent(2) == 1;
    }

    @Actor
    public void actor2(ZZ_Result r) {
        cache.put(2, 2);
        r.r2 = cache.getIfPresent(1) == 1;
    }
}

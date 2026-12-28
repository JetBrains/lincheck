// Verifier's check of F2 without concurrency and without Lincheck: one thread, plain JUnit.
// Bucket.java:263 says of toListenable: "The created bucket will share same tokens with source bucket and vice versa."
// After replaceConfiguration() on one of the two, each keeps its own token count (SynchronizedBucket.java:72, 416).
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TokensInheritanceStrategy
import io.github.bucket4j.local.LocalBucket
import io.github.bucket4j.local.LockFreeBucket
import io.github.bucket4j.local.SynchronizedBucket
import io.github.bucket4j.local.ThreadUnsafeBucket
import org.junit.Test

class VerifyListenableSequentialTest {
    /**
     * Capacity 4, 4 tokens, clock fixed (no refill). Replaces the configuration through the view (capacity 5, AS_IS:
     * the 4 tokens are kept), consumes 1 through the original, reads both, then drains both views one token at a time.
     * Returns "viewAvailable,originalAvailable,drainedOriginal,drainedView,totalConsumed".
     * With one shared pool: "3,3,3,0,4".
     */
    private fun run(original: LocalBucket): String {
        val view = original.toListenable(BucketListener.NOPE)
        view.replaceConfiguration(greedyLimit(5, 5), TokensInheritanceStrategy.AS_IS)
        val first = if (original.tryConsume(1)) 1 else 0
        val viewAvailable = view.availableTokens
        val originalAvailable = original.availableTokens
        var drainedOriginal = 0
        while (drainedOriginal < 100 && original.tryConsume(1)) drainedOriginal++
        var drainedView = 0
        while (drainedView < 100 && view.tryConsume(1)) drainedView++
        return "$viewAvailable,$originalAvailable,$drainedOriginal,$drainedView,${first + drainedOriginal + drainedView}"
    }

    @Test fun sequential() {
        val sync = run(SynchronizedBucket(greedyLimit(4, 4), MathType.INTEGER_64_BITS, ManualClock(0), BucketListener.NOPE))
        val unsafe = run(ThreadUnsafeBucket(greedyLimit(4, 4), MathType.INTEGER_64_BITS, ManualClock(0), BucketListener.NOPE))
        val lockFree = run(LockFreeBucket(greedyLimit(4, 4), MathType.INTEGER_64_BITS, ManualClock(0), BucketListener.NOPE))
        println("expected (one shared pool): 3,3,3,0,4")
        println("SynchronizedBucket: $sync")
        println("ThreadUnsafeBucket: $unsafe")
        println("LockFreeBucket:     $lockFree")
        check(sync == "3,3,3,0,4") { "SynchronizedBucket views do not share tokens: $sync (expected 3,3,3,0,4)" }
    }
}

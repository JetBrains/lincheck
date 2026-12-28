// Verifier's check of F1 with real threads (no Lincheck): SynchronizedBucket.toBinarySnapshot() reads the live state
// without the lock (SynchronizedBucket.java:467-468), while tryConsume charges the limits one by one under the lock
// (BucketState64BitsInteger.java:325-326, 625).
//
// Limits: first 10^12 + 1 tokens, eight middle limits of 4 * 10^12 (never the minimum), last 10^12 tokens.
// Every refill is a yearly interval refill, so nothing is ever refilled (normalizeRefillTime, lines 661-671).
// The consumer only calls tryConsume(2): between operations the available amount is min(first, last) = last, which
// stays even. A snapshot taken after the first limit was charged and before the last one was holds
// first = last - 1, so the restored bucket reports an odd amount: a state the bucket never had.
// The method fails when it sees such a snapshot; LockFreeBucket is run the same way as a control.
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.BucketConfiguration
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TimeMeter
import io.github.bucket4j.local.LocalBucket
import io.github.bucket4j.local.LockFreeBucket
import io.github.bucket4j.local.SynchronizedBucket
import org.junit.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

class VerifySnapshotTornRealThreadsTest {
    private fun config(): BucketConfiguration {
        val b = 1_000_000_000_000L
        val year = Duration.ofDays(365)
        var builder = BucketConfiguration.builder()
        builder = builder.addLimit(Bandwidth.builder().capacity(4 * b).refillIntervally(1, year).initialTokens(b + 1).build())
        for (i in 0 until 8) {
            builder = builder.addLimit(Bandwidth.builder().capacity(4 * b).refillIntervally(1, year).build())
        }
        builder = builder.addLimit(Bandwidth.builder().capacity(b).refillIntervally(1, year).build())
        return builder.build()
    }

    /** Returns {snapshots taken, torn snapshots seen, first torn value or -1}. */
    private fun race(bucket: LocalBucket, maxMillis: Long): LongArray {
        val stop = AtomicBoolean(false)
        val consumer = Thread {
            while (!stop.get()) bucket.tryConsume(2)
        }
        consumer.start()
        var snapshots = 0L
        var torn = 0L
        var firstTorn = -1L
        val deadline = System.currentTimeMillis() + maxMillis
        while (System.currentTimeMillis() < deadline && torn < 3) {
            val restored = LocalBucket.fromBinarySnapshot(bucket.toBinarySnapshot()).availableTokens
            snapshots++
            if (restored % 2 != 0L) {
                torn++
                if (firstTorn < 0) firstTorn = restored
            }
        }
        stop.set(true)
        consumer.join()
        return longArrayOf(snapshots, torn, firstTorn)
    }

    @Test fun realThreads() {
        val sync = SynchronizedBucket(config(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)
        val s = race(sync, 30_000)
        println("SynchronizedBucket: snapshots=${s[0]} torn=${s[1]} firstTornAvailable=${s[2]} finalAvailable=${sync.availableTokens}")
        val lockFree = LockFreeBucket(config(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)
        val l = race(lockFree, 5_000)
        println("LockFreeBucket (control): snapshots=${l[0]} torn=${l[1]} firstTornAvailable=${l[2]}")
        check(s[1] == 0L) { "SynchronizedBucket: ${s[1]} of ${s[0]} snapshots restored an odd amount (first: ${s[2]}), a state the bucket never had" }
    }

    /**
     * The same unlocked read against a refill instead of a consumption. One greedy limit, 1000 tokens per ms, starts
     * empty, capacity 10^15 (never full); nobody consumes. A refill writes the time slot first and the token slot
     * afterwards (BucketState64BitsInteger.java:460, 522). A snapshot that copies the old time and the new token count
     * restores a bucket that refills the same milliseconds a second time. Greedy refill is exact integer arithmetic,
     * so a snapshot of a real state, restored and refilled to now, can never have more tokens than the live bucket
     * asked right afterwards. The method fails when it does.
     */
    @Test fun refillRealThreads() {
        val config = BucketConfiguration.builder()
            .addLimit(Bandwidth.builder().capacity(1_000_000_000_000_000L).refillGreedy(1_000_000, Duration.ofSeconds(1)).initialTokens(0).build())
            .build()
        val bucket = SynchronizedBucket(config, MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)
        val stop = AtomicBoolean(false)
        val refresher = Thread {
            while (!stop.get()) bucket.availableTokens
        }
        refresher.start()
        var snapshots = 0L
        var over = 0L
        var maxExcess = 0L
        var example = ""
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && over < 3) {
            val restored = LocalBucket.fromBinarySnapshot(bucket.toBinarySnapshot()).availableTokens
            val live = bucket.availableTokens
            snapshots++
            if (restored > live) {
                over++
                if (restored - live > maxExcess) maxExcess = restored - live
                if (example.isEmpty()) example = "restored=$restored live=$live"
            }
        }
        stop.set(true)
        refresher.join()
        println("SynchronizedBucket refill: snapshots=$snapshots restoredAboveLive=$over maxExcess=$maxExcess first: $example")
        check(over == 0L) { "SynchronizedBucket: $over of $snapshots restored buckets had more tokens than the live bucket ever had (max excess $maxExcess; $example)" }
    }
}

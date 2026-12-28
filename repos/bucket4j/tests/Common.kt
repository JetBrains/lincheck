// Bucket4j 8.23.0 — helpers shared by the tests.
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.BucketConfiguration
import io.github.bucket4j.TimeMeter
import java.time.Duration

/**
 * A clock the test sets by hand. The tests set it only in the constructor, never inside an operation:
 * every bucket reads the clock before its CAS loop or lock, so a clock moved by a parallel operation would make
 * the clock itself part of the shared state and produce "violations" that a real clock cannot.
 */
class ManualClock(@Volatile var now: Long = 0) : TimeMeter {
    override fun currentTimeNanos(): Long = now
    override fun isWallClockBased(): Boolean = false
}

/** One limit of [capacity] tokens, refilled greedily at one token per 10 ns, starting with [initial] tokens. */
fun greedyLimit(capacity: Long, initial: Long): BucketConfiguration =
    BucketConfiguration.builder()
        .addLimit(Bandwidth.builder().capacity(capacity).refillGreedy(1, Duration.ofNanos(10)).initialTokens(initial).build())
        .build()

/**
 * Two limits that refill once a year: 10 tokens (3 at the start) and 2 tokens (2 at the start).
 * Available = min(3, 2) = 2. Serialization requires the wall clock (`TimeMeter.SYSTEM_MILLISECONDS`), but an
 * interval refill writes nothing when the time is not a full period after the last refill: `normalizeRefillTime`
 * (lines 661-671) returns the last refill time and `refill` returns at line 457. That holds within a year of real time
 * and also for the fixed time the model checker returns from `System.currentTimeMillis()` inside a checked
 * execution (1337 ms, earlier than the creation time), so the runs stay deterministic.
 */
fun twoYearlyLimits(): BucketConfiguration =
    BucketConfiguration.builder()
        .addLimit(Bandwidth.builder().capacity(10).refillIntervally(1, Duration.ofDays(365)).initialTokens(3).build())
        .addLimit(Bandwidth.builder().capacity(2).refillIntervally(1, Duration.ofDays(365)).build())
        .build()

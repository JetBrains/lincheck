// Bucket4j 8.23.0 — SynchronizedBucket.toBinarySnapshot() reads the bucket state without the lock,
// so a snapshot taken during a consumption holds a state that never existed (one limit consumed, the other not).
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TimeMeter
import io.github.bucket4j.local.LocalBucket
import io.github.bucket4j.local.SynchronizedBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSynchronizedSnapshotTornTest {
    // Serialization accepts only TimeMeter.SYSTEM_MILLISECONDS (SynchronizedBucket.java:463); the yearly interval
    // refill keeps the runs deterministic (see twoYearlyLimits). Available: min(3, 2) = 2.
    private val bucket = SynchronizedBucket(twoYearlyLimits(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)

    @Operation fun tryConsume(n: Int): Boolean = bucket.tryConsume(n.toLong())

    /** Takes a binary snapshot, restores a bucket from it and returns the tokens the restored bucket has. */
    @Operation fun snapshotAvailable(): Long = LocalBucket.fromBinarySnapshot(bucket.toBinarySnapshot()).availableTokens

    // tryConsume(2) takes the limits from (3, 2) to (1, 0): available 2 before, 0 after.
    // A snapshot can only be 2 or 0; the torn one, (1, 2), restores a bucket with 1 token.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSynchronizedSnapshotTornTest::tryConsume, 2) }
                    thread { actor(FindingSynchronizedSnapshotTornTest::snapshotAvailable) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialize the serialization classes (enum switch maps, adapters, versions) before Lincheck starts.
        init { snapshotWarmUp() }
    }
}

/** Runs one snapshot round trip of each local bucket kind outside the checked executions. */
fun snapshotWarmUp() {
    val s = SynchronizedBucket(twoYearlyLimits(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)
    s.tryConsume(1)
    LocalBucket.fromBinarySnapshot(s.toBinarySnapshot()).availableTokens
    val l = io.github.bucket4j.local.LockFreeBucket(twoYearlyLimits(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)
    l.tryConsume(1)
    LocalBucket.fromBinarySnapshot(l.toBinarySnapshot()).availableTokens
}

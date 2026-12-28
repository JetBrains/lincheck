// Bucket4j 8.23.0 — the scenario of FindingSynchronizedSnapshotTornTest against LockFreeBucket, whose serializer
// reads one published (never mutated) state through stateRef.get() (LockFreeBucket.java:555).
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TimeMeter
import io.github.bucket4j.local.LocalBucket
import io.github.bucket4j.local.LockFreeBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LockFreeBucketSnapshotTest {
    private val bucket = LockFreeBucket(twoYearlyLimits(), MathType.INTEGER_64_BITS, TimeMeter.SYSTEM_MILLISECONDS, BucketListener.NOPE)

    @Operation fun tryConsume(n: Int): Boolean = bucket.tryConsume(n.toLong())
    @Operation fun snapshotAvailable(): Long = LocalBucket.fromBinarySnapshot(bucket.toBinarySnapshot()).availableTokens

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(LockFreeBucketSnapshotTest::tryConsume, 2) }
                    thread { actor(LockFreeBucketSnapshotTest::snapshotAvailable) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { snapshotWarmUp() }
    }
}

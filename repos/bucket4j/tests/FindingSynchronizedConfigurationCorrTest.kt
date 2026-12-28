// Bucket4j 8.23.0 — SynchronizedBucket.getConfiguration() reads the configuration field without the lock
// (SynchronizedBucket.java:425); replaceConfiguration() writes it under the lock (line 417).
// Minimized from SynchronizedBucketTest's jmm failure: two plain reads of the field in one thread see the new and then
// the old configuration (read-read incoherence).
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TokensInheritanceStrategy
import io.github.bucket4j.local.SynchronizedBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSynchronizedConfigurationCorrTest {
    private val clock = ManualClock(0)
    private val bucket = SynchronizedBucket(greedyLimit(3, 3), MathType.INTEGER_64_BITS, clock, BucketListener.NOPE)
    private val bigger = greedyLimit(4, 4)

    @Operation fun replaceConfiguration() = bucket.replaceConfiguration(bigger, TokensInheritanceStrategy.AS_IS)
    @Operation fun capacity(): Long = bucket.configuration.bandwidths[0].capacity

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSynchronizedConfigurationCorrTest::replaceConfiguration) }
                    thread { actor(FindingSynchronizedConfigurationCorrTest::capacity); actor(FindingSynchronizedConfigurationCorrTest::capacity) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

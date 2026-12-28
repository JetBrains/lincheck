// Bucket4j 8.23.0 — SynchronizedBucket: a BucketState mutated in place under a ReentrantLock;
// getConfiguration() reads the configuration field without the lock (SynchronizedBucket.java:425).
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TokensInheritanceStrategy
import io.github.bucket4j.local.SynchronizedBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "n", gen = IntGen::class, conf = "1:2")
class SynchronizedBucketTest {
    private val clock = ManualClock(0)
    // Same shape as LockFreeBucketTest: capacity 3, one token at time 0, one more refilled at 10 ns by the first operation.
    private val bucket = SynchronizedBucket(greedyLimit(3, 1), MathType.INTEGER_64_BITS, clock, BucketListener.NOPE)
    private val bigger = greedyLimit(4, 4)

    init { clock.now = 10 }

    @Operation fun tryConsume(@Param(name = "n") n: Int): Boolean = bucket.tryConsume(n.toLong())
    @Operation fun tryConsumeAsMuchAsPossible(): Long = bucket.tryConsumeAsMuchAsPossible()
    @Operation fun addTokens(@Param(name = "n") n: Int) = bucket.addTokens(n.toLong())
    @Operation fun reset() = bucket.reset()
    @Operation fun replaceConfiguration() = bucket.replaceConfiguration(bigger, TokensInheritanceStrategy.AS_IS)
    @Operation fun getAvailableTokens(): Long = bucket.availableTokens
    @Operation fun capacity(): Long = bucket.configuration.bandwidths[0].capacity

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The unlocked read of the configuration against a replacement.
            addCustomScenario {
                parallel {
                    thread { actor(SynchronizedBucketTest::replaceConfiguration); actor(SynchronizedBucketTest::tryConsume, 1) }
                    thread { actor(SynchronizedBucketTest::capacity); actor(SynchronizedBucketTest::capacity) }
                }
            }
            // Two tokens: both consumptions cannot succeed (over-consumption).
            addCustomScenario {
                parallel {
                    thread { actor(SynchronizedBucketTest::tryConsume, 2) }
                    thread { actor(SynchronizedBucketTest::tryConsume, 1); actor(SynchronizedBucketTest::getAvailableTokens) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

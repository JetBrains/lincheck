// Bucket4j 8.23.0 — LockFreeBucket: read-clone-update-CAS of a BucketState on an AtomicReference.
// Checks that a state published by the CAS is never changed afterwards and that tokens are never over-consumed.
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TokensInheritanceStrategy
import io.github.bucket4j.local.LockFreeBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "n", gen = IntGen::class, conf = "1:2")
class LockFreeBucketTest {
    private val clock = ManualClock(0)
    // Capacity 3, one token at time 0; the clock then moves to 10 ns, so the first operation of every thread refills
    // one token (2 available) inside its CAS loop, and a retried CAS copies a state that is already refilled.
    private val bucket = LockFreeBucket(greedyLimit(3, 1), MathType.INTEGER_64_BITS, clock, BucketListener.NOPE)
    private val bigger = greedyLimit(4, 4)

    init { clock.now = 10 }

    @Operation fun tryConsume(@Param(name = "n") n: Int): Boolean = bucket.tryConsume(n.toLong())
    @Operation fun tryConsumeAsMuchAsPossible(): Long = bucket.tryConsumeAsMuchAsPossible()
    @Operation fun addTokens(@Param(name = "n") n: Int) = bucket.addTokens(n.toLong())
    @Operation fun forceAddTokens(@Param(name = "n") n: Int) = bucket.forceAddTokens(n.toLong())
    @Operation fun reset() = bucket.reset()
    @Operation fun replaceConfiguration() = bucket.replaceConfiguration(bigger, TokensInheritanceStrategy.AS_IS)
    @Operation fun getAvailableTokens(): Long = bucket.availableTokens
    @Operation fun canConsume(@Param(name = "n") n: Int): Boolean = bucket.estimateAbilityToConsume(n.toLong()).canBeConsumed()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two tokens: both consumptions cannot succeed (over-consumption).
            addCustomScenario {
                parallel {
                    thread { actor(LockFreeBucketTest::tryConsume, 2) }
                    thread { actor(LockFreeBucketTest::tryConsume, 1); actor(LockFreeBucketTest::getAvailableTokens) }
                }
            }
            // A configuration replacement that has to retry its CAS against a consumption or an addition.
            addCustomScenario {
                initial { actor(LockFreeBucketTest::tryConsume, 2) }
                parallel {
                    thread { actor(LockFreeBucketTest::replaceConfiguration); actor(LockFreeBucketTest::getAvailableTokens) }
                    thread { actor(LockFreeBucketTest::addTokens, 2); actor(LockFreeBucketTest::tryConsumeAsMuchAsPossible) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(LockFreeBucketTest::reset); actor(LockFreeBucketTest::tryConsume, 2) }
                    thread { actor(LockFreeBucketTest::forceAddTokens, 2); actor(LockFreeBucketTest::tryConsumeAsMuchAsPossible) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

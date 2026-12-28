// Bucket4j 8.23.0 — SynchronizedBucket.toListenable(): "The created bucket will share same tokens with source bucket
// and vice versa" (Bucket.java:263). The view shares the BucketState object, but replaceConfiguration() replaces the
// state field of the instance it is called on only (SynchronizedBucket.java:416), so the two stop sharing tokens.
// This is a sequential bug: it needs no concurrency, the parallel part only reads.
import io.github.bucket4j.BucketListener
import io.github.bucket4j.MathType
import io.github.bucket4j.TokensInheritanceStrategy
import io.github.bucket4j.local.SynchronizedBucket
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSynchronizedListenableTest {
    private val clock = ManualClock(0)   // never moves: no refill
    private val original = SynchronizedBucket(greedyLimit(4, 4), MathType.INTEGER_64_BITS, clock, BucketListener.NOPE)
    private val view = original.toListenable(BucketListener.NOPE)
    private val bigger = greedyLimit(5, 5)

    @Operation fun replaceViaView() = view.replaceConfiguration(bigger, TokensInheritanceStrategy.AS_IS)
    @Operation fun consumeViaOriginal(): Boolean = original.tryConsume(1)
    @Operation fun availableViaView(): Long = view.availableTokens
    @Operation fun availableViaOriginal(): Long = original.availableTokens

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // The class itself has the bug, so it cannot be its own specification.
            sequentialSpecification = SharedTokensSpec::class.java
            addCustomScenario {
                initial {
                    actor(FindingSynchronizedListenableTest::replaceViaView)
                    actor(FindingSynchronizedListenableTest::consumeViaOriginal)
                }
                parallel {
                    thread { actor(FindingSynchronizedListenableTest::availableViaView) }
                    thread { actor(FindingSynchronizedListenableTest::availableViaOriginal) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * What the documentation promises: one pool of tokens behind both views. The clock never moves, and an AS_IS
 * replacement from capacity 4 to capacity 5 keeps the 4 tokens (BucketState64BitsInteger.replaceBandwidthAsIs, line 205).
 */
class SharedTokensSpec {
    private var tokens = 4L
    fun replaceViaView() {}
    fun consumeViaOriginal(): Boolean = if (tokens >= 1) { tokens--; true } else false
    fun availableViaView(): Long = tokens
    fun availableViaOriginal(): Long = tokens
}

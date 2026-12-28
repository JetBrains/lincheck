// resilience4j-core 2.4.0 — LockFreeFixedSizeSlidingWindowMetrics with a window of ONE call:
// the first record() swings headRef to head.next == null, the second record() dereferences it.
// Single-threaded: no interleaving and no relaxed memory is involved.
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowSynchronizationStrategy
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType
import io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine
import io.github.resilience4j.core.metrics.LockFreeFixedSizeSlidingWindowMetrics
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class FindingLockFreeCountWindowOfOneTest {
    private val metrics = LockFreeFixedSizeSlidingWindowMetrics(1)

    @Operation fun record(outcome: Int): String =
        render(metrics.record(1, TimeUnit.MILLISECONDS, outcomeOf(outcome)))

    /** A window of the last one call: the snapshot returned by record() is exactly the recorded call. */
    class WindowOfOne {
        fun record(outcome: Int): String {
            val failed = if (outcome == 1 || outcome == 3) 1 else 0   // ERROR, SLOW_ERROR
            val slow = if (outcome == 2 || outcome == 3) 1 else 0     // SLOW_SUCCESS, SLOW_ERROR
            val slowFailed = if (outcome == 3) 1 else 0
            return "calls=1 failed=$failed slow=$slow slowFailed=$slowFailed ms=1"
        }
    }

    // One thread records a success and then an error.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingLockFreeCountWindowOfOneTest::record, 0)
                        actor(FindingLockFreeCountWindowOfOneTest::record, 1)
                    }
                }
            }
            sequentialSpecification = WindowOfOne::class.java
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * The same through the public API, without any checker: a CLOSED circuit breaker with a legal
     * count-based window of one call and the LOCK_FREE strategy fails on its second recorded call.
     * Passes when the NullPointerException is thrown.
     */
    @Test fun publicApiReproducer() {
        val config = CircuitBreakerConfig.custom()
            .slidingWindow(1, 1, SlidingWindowType.COUNT_BASED, SlidingWindowSynchronizationStrategy.LOCK_FREE)
            .build()
        val circuitBreaker = CircuitBreakerStateMachine("test", config)
        circuitBreaker.onSuccess(1, TimeUnit.MILLISECONDS)
        val failure = runCatching { circuitBreaker.onSuccess(1, TimeUnit.MILLISECONDS) }.exceptionOrNull()
        println("second onSuccess threw: $failure")
        failure?.printStackTrace(System.out)
        check(failure is NullPointerException) { "expected NullPointerException, got $failure" }
    }
}

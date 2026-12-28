// failsafe 3.3.2 — CircuitBreaker: a failure recorded through a CLOSED state object that is no longer current
// re-opens a HALF_OPEN breaker that has recorded no trial result.
// CircuitBreakerImpl.recordFailure reads the state (`state.get()`) and only then enters the state's
// synchronized recordFailure; if the breaker opens and half-opens in between, the old ClosedState counts the
// failure in its own window (now 2 of 2) and calls breaker.open(), which leaves HALF_OPEN for OPEN.
// Same config as CircuitBreakerTest: 2 failures of 2 open it, zero delay, 2 trials in HALF_OPEN.
import dev.failsafe.CircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class FindingCircuitBreakerStaleClosedStateTest {
    private val breaker: CircuitBreaker<Any?> = CircuitBreaker.builder<Any?>()
        .withFailureThreshold(2)
        .withDelay(Duration.ZERO)
        .build()

    @Operation fun tryAcquirePermit(): Boolean = breaker.tryAcquirePermit()
    @Operation fun recordFailure() = breaker.recordFailure()
    @Operation fun getState(): CircuitBreaker.State = breaker.state

    // One failure recorded; one thread records a failure while the other records a failure (which opens the
    // breaker) and acquires a permit (which half-opens it). Every sequential order ends HALF_OPEN.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCircuitBreakerStaleClosedStateTest::recordFailure) }
                parallel {
                    thread { actor(FindingCircuitBreakerStaleClosedStateTest::recordFailure) }
                    thread {
                        actor(FindingCircuitBreakerStaleClosedStateTest::recordFailure)
                        actor(FindingCircuitBreakerStaleClosedStateTest::tryAcquirePermit)
                    }
                }
                post { actor(FindingCircuitBreakerStaleClosedStateTest::getState) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { FailsafeWarmUp.ensure() } }
}

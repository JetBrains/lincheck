// failsafe 3.3.2 — CircuitBreaker (count based), driven through the calls Failsafe's CircuitBreakerExecutor
// makes: tryAcquirePermit before an execution, recordSuccess / recordFailure after it.
// Opens after 2 failures of the last 2 executions; zero delay, so a tryAcquirePermit on an OPEN breaker
// half-opens it at once (no clock dependence: System.nanoTime() - startTime >= 0 always holds).
// HALF_OPEN allows 2 trial executions; one success closes it, 2 failures re-open it.
import dev.failsafe.CircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class CircuitBreakerTest {
    private val breaker: CircuitBreaker<Any?> = CircuitBreaker.builder<Any?>()
        .withFailureThreshold(2)
        .withDelay(Duration.ZERO)
        .build()

    @Operation fun tryAcquirePermit(): Boolean = breaker.tryAcquirePermit()
    @Operation fun recordSuccess() = breaker.recordSuccess()
    @Operation fun recordFailure() = breaker.recordFailure()
    @Operation fun getState(): CircuitBreaker.State = breaker.state

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { FailsafeWarmUp.ensure() } }
}

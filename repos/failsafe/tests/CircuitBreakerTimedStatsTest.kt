// failsafe 3.3.2 — CircuitBreaker (time based): its CLOSED state keeps its results in TimedCircuitStats, whose
// counters (Stat.successes / Stat.failures) are plain ints written under the stats monitor and read by
// getFailureCount / getSuccessCount / getExecutionCount without it — the only plain cross-thread fields of the
// circuit breaker. (CountingCircuitStats, the count-based twin, declares the same counters volatile.)
// Opens when 3 of the executions of the last hour failed; the window has 10 buckets of 6 minutes, so no bucket
// expires during a run. Default delay (1 minute): an OPEN breaker stays OPEN for the whole run.
import dev.failsafe.CircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class CircuitBreakerTimedStatsTest {
    private val breaker: CircuitBreaker<Any?> = CircuitBreaker.builder<Any?>()
        .withFailureThreshold(3, Duration.ofHours(1))
        .build()

    @Operation fun tryAcquirePermit(): Boolean = breaker.tryAcquirePermit()
    @Operation fun recordSuccess() = breaker.recordSuccess()
    @Operation fun recordFailure() = breaker.recordFailure()
    @Operation fun getState(): CircuitBreaker.State = breaker.state
    @Operation fun getFailureCount(): Long = breaker.failureCount
    @Operation fun getSuccessCount(): Int = breaker.successCount

    // The custom scenario targets the plain counters: a reader that sees the later failure must also see
    // the earlier success. Then random scenarios over the whole operation set.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(CircuitBreakerTimedStatsTest::recordSuccess)
                        actor(CircuitBreakerTimedStatsTest::recordFailure)
                    }
                    thread {
                        actor(CircuitBreakerTimedStatsTest::getFailureCount)
                        actor(CircuitBreakerTimedStatsTest::getSuccessCount)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { FailsafeWarmUp.ensure() } }
}

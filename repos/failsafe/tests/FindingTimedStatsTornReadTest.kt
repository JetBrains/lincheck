// failsafe 3.3.2 — CircuitBreaker (time based): getFailureCount() sees a failure that was recorded after a success,
// and the following getSuccessCount() still returns 0.
// TimedCircuitStats keeps its counters in plain int fields (Stat.successes / Stat.failures), written under the
// stats monitor (recordSuccess / recordFailure) and read by the getters without it.
// Same config as CircuitBreakerTimedStatsTest: 3 failures in one hour open it; no bucket expires during a run.
import dev.failsafe.CircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class FindingTimedStatsTornReadTest {
    private val breaker: CircuitBreaker<Any?> = CircuitBreaker.builder<Any?>()
        .withFailureThreshold(3, Duration.ofHours(1))
        .build()

    @Operation fun recordSuccess() = breaker.recordSuccess()
    @Operation fun recordFailure() = breaker.recordFailure()
    @Operation fun getFailureCount(): Long = breaker.failureCount
    @Operation fun getSuccessCount(): Int = breaker.successCount

    // One thread records a success and then a failure; the other reads the failure count, then the success count.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingTimedStatsTornReadTest::recordSuccess)
                        actor(FindingTimedStatsTornReadTest::recordFailure)
                    }
                    thread {
                        actor(FindingTimedStatsTornReadTest::getFailureCount)
                        actor(FindingTimedStatsTornReadTest::getSuccessCount)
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

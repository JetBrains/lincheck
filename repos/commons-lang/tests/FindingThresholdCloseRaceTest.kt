// commons-lang3 3.22.0 — ThresholdCircuitBreaker: a close() that runs at the same time as an increment that trips
// the breaker leaves it open with a zero counter.
// close() is two steps (ThresholdCircuitBreaker.java:98-101): changeState(CLOSED), a CAS that does nothing on a
// closed breaker, then used.set(0). An increment that runs between the two steps counts on the old counter, opens the
// breaker, and the reset then wipes the count that opened it.
import org.apache.commons.lang3.concurrent.ThresholdCircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingThresholdCloseRaceTest {
    companion object {
        init { warmUpThresholdBreaker() }
    }

    // Opens when the counter exceeds 2.
    private val breaker = ThresholdCircuitBreaker(2L)

    // No return value: the failure must not depend on the documented "increment, then check the current state"
    // semantics of the result (see ThresholdCircuitBreakerTest); it shows in the final state alone.
    @Operation fun inc(d: Int) { breaker.incrementAndCheckState(d.toLong()) }
    @Operation fun closeBreaker() = breaker.close()
    @Operation fun isOpen(): Boolean = breaker.isOpen

    // Counter 2 (closed). One thread adds 1 (trips the breaker), the other closes it; then the state is read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingThresholdCloseRaceTest::inc, 2) }
                parallel {
                    thread { actor(FindingThresholdCloseRaceTest::inc, 1) }
                    thread { actor(FindingThresholdCloseRaceTest::closeBreaker) }
                }
                post { actor(FindingThresholdCloseRaceTest::isOpen) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

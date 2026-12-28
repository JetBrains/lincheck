// commons-lang3 3.22.0 — EventCountCircuitBreaker: a close() that runs at the same time as the event that trips the
// breaker leaves it open with a fresh, empty check interval.
// close() is two steps (EventCountCircuitBreaker.java:428-431): changeState(CLOSED), a CAS that does nothing on a
// closed breaker, then a new CheckIntervalData(0, now). An increment between the two steps counts on the old interval,
// opens the breaker, and the reset then discards the count that opened it.
// The clock is constant, so no check interval ever ends (not the documented short-interval race).
package org.apache.commons.lang3.concurrent

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingEventCountCloseRaceTest {
    companion object {
        init { warmUpEventCountBreaker() }
    }

    private val breaker = FixedClockEventCountCircuitBreaker()

    // No return value: the failure shows in the final state alone (see EventCountCircuitBreakerTest).
    @Operation fun inc() { breaker.incrementAndCheckState() }
    @Operation fun closeBreaker() = breaker.close()
    @Operation fun isOpen(): Boolean = breaker.isOpen

    // One event counted (closed). One thread reports the second event (trips the breaker), the other closes it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingEventCountCloseRaceTest::inc) }
                parallel {
                    thread { actor(FindingEventCountCloseRaceTest::inc) }
                    thread { actor(FindingEventCountCloseRaceTest::closeBreaker) }
                }
                post { actor(FindingEventCountCloseRaceTest::isOpen) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

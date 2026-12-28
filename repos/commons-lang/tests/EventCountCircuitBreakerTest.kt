// commons-lang3 3.22.0 — EventCountCircuitBreaker: incrementAndCheckState / checkState / open / close / isOpen,
// checked for linearizability with a constant clock.
// In the library's package: the clock, nanoTime(), is package-private (EventCountCircuitBreaker.java:511).
// With a constant clock no check interval ever ends, so the documented races of short intervals
// ("If the intervals become too short, there might be race conditions causing spurious state transitions") are out.
// State and counter are AtomicReferences of immutable objects: jmm cannot differ from sc here.
package org.apache.commons.lang3.concurrent

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Opens when more than 1 event arrives in a check interval; the clock never moves. */
class FixedClockEventCountCircuitBreaker : EventCountCircuitBreaker(1, 1, TimeUnit.DAYS) {
    override fun nanoTime(): Long = 0L
}

/** Initializes the breaker classes (State enum, strategy map) before the checker starts. */
internal fun warmUpEventCountBreaker() {
    val b = FixedClockEventCountCircuitBreaker()
    b.incrementAndCheckState()
    b.incrementAndCheckState()
    b.checkState()
    b.close()
    b.open()
    b.isOpen
}

class EventCountCircuitBreakerTest {
    companion object {
        init { warmUpEventCountBreaker() }
    }

    private val breaker = FixedClockEventCountCircuitBreaker()

    // Return values are left out (as in ThresholdCircuitBreakerTest): incrementAndCheckState and checkState return
    // whether the breaker "is now closed" (CircuitBreaker.java), a reading of the state during the call that a
    // concurrent open() or close() may change. The state is observed through isOpen() instead.
    @Operation fun inc() { breaker.incrementAndCheckState() }
    @Operation fun checkState() { breaker.checkState() }
    @Operation fun openBreaker() = breaker.open()
    @Operation fun closeBreaker() = breaker.close()
    @Operation fun isOpen(): Boolean = breaker.isOpen

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

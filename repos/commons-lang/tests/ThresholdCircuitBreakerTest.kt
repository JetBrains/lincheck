// commons-lang3 3.22.0 — ThresholdCircuitBreaker: incrementAndCheckState / open / close / isOpen,
// checked for linearizability. The class is documented "#Thread safe#".
// State is an AtomicReference<State>, the counter an AtomicLong: no relaxed accesses, so jmm cannot differ from sc;
// the interest is the atomicity of close() (state CAS, then counter reset) against a concurrent increment.
import org.apache.commons.lang3.concurrent.ThresholdCircuitBreaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Initializes the breaker classes (State enum, the accumulator lambda) before the checker starts. */
internal fun warmUpThresholdBreaker() {
    val b = ThresholdCircuitBreaker(2L)
    b.incrementAndCheckState(3L)
    b.close()
    b.open()
    b.isOpen
}

@Param(name = "d", gen = IntGen::class, conf = "1:2")
class ThresholdCircuitBreakerTest {
    companion object {
        init { warmUpThresholdBreaker() }
    }

    // Opens when the counter exceeds 2.
    private val breaker = ThresholdCircuitBreaker(2L)

    // The return value is left out: incrementAndCheckState is documented as "the monitored value is incremented
    // before the state check is performed" and returns whether the breaker "is now closed" (CircuitBreaker.java),
    // and the code re-reads the state (ThresholdCircuitBreaker.java:144), so a concurrent increment that trips the
    // breaker legitimately makes it return false. The first version returned it and failed on exactly that
    // (out/logs/v1-return-value/).
    @Operation fun inc(@Param(name = "d") d: Int) { breaker.incrementAndCheckState(d.toLong()) }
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

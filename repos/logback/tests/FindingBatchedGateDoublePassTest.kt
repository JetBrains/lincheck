// logback-core 1.6.8 — BatchedFixedIntervalInvocationGate with a batch of one: two concurrent calls at the same
// time both proceed. One caller checks the lull deadline before the other sets it (line 143), then takes the token
// the other has just re-armed (lines 148-158).
import ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate
import ch.qos.logback.core.util.Duration
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBatchedGateDoublePassTest {
    private val gate = BatchedFixedIntervalInvocationGate(1, Duration.buildByMilliseconds(10.0))

    @Operation fun isTooSoon(t: Int): Boolean = gate.isTooSoon(t.toLong())

    // A fresh gate (one token, lull of 10 ms); two threads call it at time 5; then a third call at time 5.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBatchedGateDoublePassTest::isTooSoon, 5) }
                    thread { actor(FindingBatchedGateDoublePassTest::isTooSoon, 5) }
                }
                post { actor(FindingBatchedGateDoublePassTest::isTooSoon, 5) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

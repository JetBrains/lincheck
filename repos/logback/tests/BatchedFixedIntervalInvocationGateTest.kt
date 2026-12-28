// logback-core 1.6.8 — ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate (since 1.6.3):
// batches of 2 passages separated by a lull of 10 ms. The caller passes the time, so the test is deterministic;
// all times lie in 0..2 ms, so after the first batch every call falls into the lull.
// Checked for linearizability under sequential consistency and under the relaxed Java memory model.
import ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate
import ch.qos.logback.core.util.Duration
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "t", gen = IntGen::class, conf = "0:2")
class BatchedFixedIntervalInvocationGateTest {
    private val gate = BatchedFixedIntervalInvocationGate(2, Duration.buildByMilliseconds(10.0))

    @Operation fun isTooSoon(@Param(name = "t") t: Int): Boolean = gate.isTooSoon(t.toLong())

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

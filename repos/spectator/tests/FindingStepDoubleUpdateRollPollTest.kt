// Verifier's test. Spectator 1.10.12 — StepDouble, the step value AtlasCounter uses: an update at time 10 rolls the
// step over while the publisher polls at time 10, and the poll returns the value of the step before [0, 10).
// The update adds 0.0 and returns nothing, so the other interleaving (an update counted in the step being closed,
// recorded as BY-DESIGN) cannot change any result: the only wrong result left is the stale poll of F1.
import com.netflix.spectator.api.ManualClock
import com.netflix.spectator.api.spectatorWarmup
import com.netflix.spectator.impl.StepDouble
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStepDoubleUpdateRollPollTest {
    // Step of 10 ms and the clock at 0: the first interval is [0, 10).
    private val v = StepDouble(0.0, ManualClock(), 10L)

    @Operation fun add1(now: Int): Double = v.addAndGet(now.toLong(), 1.0)
    @Operation fun add0(now: Int) { v.addAndGet(now.toLong(), 0.0) }
    @Operation fun poll(now: Int): Double = v.poll(now.toLong())

    // 1.0 added in [0, 10); at time 10 an update rolls the step over while the poller asks for the last completed
    // interval, [0, 10), which holds 1.0 in every sequential order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingStepDoubleUpdateRollPollTest::add1, 0) }
                parallel {
                    thread { actor(FindingStepDoubleUpdateRollPollTest::add0, 10) }
                    thread { actor(FindingStepDoubleUpdateRollPollTest::poll, 10) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}

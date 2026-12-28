// Spectator 1.10.12 — StepDouble, the twin of StepLong that AtlasCounter uses: the same scenario as
// FindingStepLongPollStaleTest. poll(now) returns the value of the interval before the last completed one
// when another thread is rolling the step over at the same time.
import com.netflix.spectator.api.ManualClock
import com.netflix.spectator.api.spectatorWarmup
import com.netflix.spectator.impl.StepDouble
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStepDoublePollStaleTest {
    // Step of 10 ms and the clock at 0: the first interval is [0, 10).
    private val v = StepDouble(0.0, ManualClock(), 10L)

    @Operation fun add(now: Int): Double = v.addAndGet(now.toLong(), 1.0)
    @Operation fun poll(now: Int): Double = v.poll(now.toLong())

    // 1.0 added in [0, 10); at time 10 an updater adds (and rolls the step over) while the poller
    // asks for the last completed interval, [0, 10), which holds 1.0.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingStepDoublePollStaleTest::add, 0) }
                parallel {
                    thread { actor(FindingStepDoublePollStaleTest::add, 10) }
                    thread { actor(FindingStepDoublePollStaleTest::poll, 10) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}

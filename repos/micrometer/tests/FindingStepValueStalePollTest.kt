// Micrometer 1.18.0 — StepValue.poll(): while one thread rolls the step over, a second poll() of the same step
// returns the value of the step before the last completed one.
import io.micrometer.core.instrument.step.StepLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStepValueStalePollTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { StepLong(ManualClock(), 1).poll() } }

    private val clock = ManualClock()
    private val value = StepLong(clock, 1)

    @Operation fun add(v: Int) { value.current.add(v.toLong()) }
    @Operation fun poll(): Long = value.poll()
    @Operation fun tick() { clock.advance(1) }

    // 5 recorded in step 0, the clock moved into step 1; two threads ask for the last completed step.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingStepValueStalePollTest::add, 5)
                    actor(FindingStepValueStalePollTest::tick)
                }
                parallel {
                    thread { actor(FindingStepValueStalePollTest::poll) }
                    thread { actor(FindingStepValueStalePollTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Micrometer 1.18.0 — TimeWindowMax: two threads that cross the same rotation boundary rotate the ring twice,
// so a sample that must stay visible for expiry * bufferLength disappears after one expiry.
import io.micrometer.core.instrument.distribution.TimeWindowMax
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTimeWindowMaxDoubleRotateTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { TimeWindowMax(ManualClock(), 1, 2).apply { record(1.0); poll() } } }

    private val clock = ManualClock()
    private val max = TimeWindowMax(clock, 1, 2)

    @Operation fun record(v: Int) { max.record(v.toDouble()) }
    @Operation fun poll(): Int = max.poll().toInt()
    @Operation fun tick() { clock.advance(1) }

    // 5 recorded at t = 0, the clock moved to t = 1 (one rotation due); two threads poll.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingTimeWindowMaxDoubleRotateTest::record, 5)
                    actor(FindingTimeWindowMaxDoubleRotateTest::tick)
                }
                parallel {
                    thread { actor(FindingTimeWindowMaxDoubleRotateTest::poll) }
                    thread { actor(FindingTimeWindowMaxDoubleRotateTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

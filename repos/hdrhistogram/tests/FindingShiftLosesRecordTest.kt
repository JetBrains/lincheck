// HdrHistogram 2.2.2 — ConcurrentHistogram: recordValue concurrent with shiftValuesLeft
// (ConcurrentHistogram.incrementCountAtIndex reads the volatile field activeCounts three times).
import org.HdrHistogram.ConcurrentHistogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingShiftLosesRecordTest {
    private val histogram = ConcurrentHistogram(1L, 15L, 0) // counts for 0, 1, 2-3, 4-7, 8-15; auto-resize off

    @Operation fun record(value: Long) = histogram.recordValue(value)
    @Operation fun shiftLeft(orders: Int) = histogram.shiftValuesLeft(orders)
    @Operation fun counts(): String = describeCounts(histogram)

    // Two values 1 are recorded (two, so that the shift cannot take its "only zeros recorded" shortcut).
    // One thread records a 0 while the other shifts all values left by one binary order of magnitude.
    // In either order the result is one 0 and two values 2. The histogram is read when it is at rest.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingShiftLosesRecordTest::record, 1L)
                    actor(FindingShiftLosesRecordTest::record, 1L)
                }
                parallel {
                    thread { actor(FindingShiftLosesRecordTest::record, 0L) }
                    thread { actor(FindingShiftLosesRecordTest::shiftLeft, 1) }
                }
                post { actor(FindingShiftLosesRecordTest::counts) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}

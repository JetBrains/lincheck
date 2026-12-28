// HdrHistogram 2.2.2 — ConcurrentHistogram: recordValue concurrent with shiftValuesLeft
// (AbstractHistogram.recordSingleValue updates the maximum after and outside the counting step,
// AbstractHistogram.shiftValuesLeft resets the maximum before the shift and rebuilds it afterwards).
import org.HdrHistogram.ConcurrentHistogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingShiftStaleMaxTest {
    private val histogram = ConcurrentHistogram(1L, 15L, 0) // counts for 0, 1, 2-3, 4-7, 8-15; auto-resize off

    @Operation fun record(value: Long) = histogram.recordValue(value)
    @Operation fun shiftLeft(orders: Int) = histogram.shiftValuesLeft(orders)
    @Operation fun counts(): String = describeCounts(histogram)

    // A value 1 is recorded. One thread records a 4 while the other shifts all values left by one binary order
    // of magnitude: either the 4 is shifted as well (counted at 8, maximum 15) or it is not (counted at 4, maximum 7).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingShiftStaleMaxTest::record, 1L) }
                parallel {
                    thread { actor(FindingShiftStaleMaxTest::record, 4L) }
                    thread { actor(FindingShiftStaleMaxTest::shiftLeft, 1) }
                }
                post { actor(FindingShiftStaleMaxTest::counts) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}

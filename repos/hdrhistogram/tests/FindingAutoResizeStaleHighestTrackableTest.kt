// HdrHistogram 2.2.2 — ConcurrentHistogram: two recordValue calls that both auto-resize the histogram
// (AbstractHistogram.handleRecordException reads countsArrayLength and writes highestTrackableValue
// after ConcurrentHistogram.resize has released its lock).
import org.HdrHistogram.ConcurrentHistogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAutoResizeStaleHighestTrackableTest {
    private val histogram = ConcurrentHistogram(0) // counts for 0, 1, 2-3; auto-resize on

    @Operation fun record(value: Long) = histogram.recordValue(value)
    @Operation fun highestTrackable(): Long = histogram.getHighestTrackableValue()
    @Operation fun counts(): String = describeCounts(histogram)
    @Operation fun roundTrip(): String = encodeAndDecode(histogram)

    // Both values are outside the initial range, 8 needs a longer counts array than 4.
    // The histogram is read, encoded and decoded when it is at rest.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAutoResizeStaleHighestTrackableTest::record, 4L) }
                    thread { actor(FindingAutoResizeStaleHighestTrackableTest::record, 8L) }
                }
                post {
                    actor(FindingAutoResizeStaleHighestTrackableTest::highestTrackable)
                    actor(FindingAutoResizeStaleHighestTrackableTest::counts)
                    actor(FindingAutoResizeStaleHighestTrackableTest::roundTrip)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}

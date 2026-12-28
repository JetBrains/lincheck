// Micrometer 1.18.0 — StepBucketHistogram: a sample recorded while the step rolls over is counted in no step,
// because the roll-over reads the bucket counts and then resets them with two separate operations.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStepBucketHistogramLostCountTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { newStepBucketHistogram(ManualClock()).takeSnapshot(0, 0.0, 0.0) } }

    private val clock = ManualClock()
    private val histogram = newStepBucketHistogram(clock)

    @Operation fun record(v: Int) { histogram.recordLong(v.toLong()) }
    @Operation fun snapshot(): List<Int> = histogram.takeSnapshot(0, 0.0, 0.0).histogramCounts().map { it.count().toInt() }
    @Operation fun tick() { clock.advance(1) }

    // One sample in step 0, the clock in step 1; a snapshot rolls step 0 over while another sample arrives;
    // afterwards step 1 is closed and read. Every sample must show up in exactly one of the two snapshots.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingStepBucketHistogramLostCountTest::record, 5)
                    actor(FindingStepBucketHistogramLostCountTest::tick)
                }
                parallel {
                    thread { actor(FindingStepBucketHistogramLostCountTest::snapshot) }
                    thread { actor(FindingStepBucketHistogramLostCountTest::record, 5) }
                }
                post {
                    actor(FindingStepBucketHistogramLostCountTest::tick)
                    actor(FindingStepBucketHistogramLostCountTest::snapshot)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

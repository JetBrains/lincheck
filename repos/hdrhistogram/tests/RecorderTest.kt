// HdrHistogram 2.2.2 — Recorder: every recorded value appears in exactly one interval histogram.
// The interval histograms are swapped under a WriterReaderPhaser (flipPhase uses lazySet).
import org.HdrHistogram.Histogram
import org.HdrHistogram.Recorder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class RecorderTest {
    private val recorder = Recorder(1L, 7L, 0) // AtomicHistogram inside: counts for 0, 1, 2-3, 4-7

    // The interval histogram of the previous sample; handed back for recycling, as in the class Javadoc.
    private var spare: Histogram = recorder.getIntervalHistogram()

    @Operation fun record(value: Long) = recorder.recordValue(value)

    // One thread samples at a time (the test keeps the histogram to recycle in a plain field).
    @Operation(nonParallelGroup = "sampler")
    fun interval(): String {
        val sample = recorder.getIntervalHistogram(spare)
        spare = sample
        return describeInterval(sample)
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(RecorderTest::record, 1L)
                        actor(RecorderTest::record, 2L)
                    }
                    thread {
                        actor(RecorderTest::interval)
                        actor(RecorderTest::interval)
                    }
                }
                post { actor(RecorderTest::interval) }
            }
            addCustomScenario {
                parallel {
                    thread {
                        actor(RecorderTest::record, 1L)
                        actor(RecorderTest::record, 4L)
                    }
                    thread {
                        actor(RecorderTest::record, 2L)
                        actor(RecorderTest::record, 4L)
                    }
                }
                post { actor(RecorderTest::interval) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}

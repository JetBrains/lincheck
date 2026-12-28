// HdrHistogram 2.2.2 — WriterReaderPhaser: the double-buffer pattern of the class Javadoc ("volatile Histogram
// activeHistogram; Histogram inactiveHistogram"), with buffers that are plain (non-atomic) counters and one writer
// thread, as in SingleWriterRecorder. The writer's plain stores reach the reader only through the phaser's volatile
// epoch counters; flipPhase initialises the end epoch of the next phase with lazySet.
import org.HdrHistogram.WriterReaderPhaser
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PhaserBuffer {
    @JvmField var count = 0
}

class WriterReaderPhaserTest {
    private val phaser = WriterReaderPhaser()

    @Volatile private var active = PhaserBuffer()
    private var inactive = PhaserBuffer()

    // "Writing is done to the perceived active version (as perceived by the writer), and only within critical
    // sections delineated by writerCriticalSectionEnter and writerCriticalSectionExit."
    @Operation(nonParallelGroup = "writer")
    fun write() {
        val criticalValueAtEnter = phaser.writerCriticalSectionEnter()
        try {
            active.count++
        } finally {
            phaser.writerCriticalSectionExit(criticalValueAtEnter)
        }
    }

    // "Only readers switch the perceived roles of the active and inactive data structures. They do so only while
    // under readerLock() protection and only before calling flipPhase()."
    // Returns the number of writes since the previous sample.
    @Operation(nonParallelGroup = "reader")
    fun sample(): Int {
        phaser.readerLock()
        try {
            inactive.count = 0
            val previouslyInactive = inactive
            inactive = active
            active = previouslyInactive
            phaser.flipPhase()
            return inactive.count
        } finally {
            phaser.readerUnlock()
        }
    }

    // Three samples, so that both end epochs are re-initialised by lazySet while the writer is active.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(WriterReaderPhaserTest::write)
                        actor(WriterReaderPhaserTest::write)
                        actor(WriterReaderPhaserTest::write)
                    }
                    thread {
                        actor(WriterReaderPhaserTest::sample)
                        actor(WriterReaderPhaserTest::sample)
                        actor(WriterReaderPhaserTest::sample)
                    }
                }
                post { actor(WriterReaderPhaserTest::sample) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}

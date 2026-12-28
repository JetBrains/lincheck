// Telegram-Android @4a0740dc — org.telegram.messenger.AnimatedFileDrawableStream: the lost wakeup. read() asks the
// download how many bytes are there (line 65); if none, it creates a CountDownLatch in the plain field
// `countDownLatch` (line 78) and waits on it (line 99). The download's thread (Utilities.stageQueue) calls
// newDataAvailable() for every new part (FileLoadOperation.java:678, 687-693), which counts the latch down only if the
// field holds one (lines 180-183). A part that arrives after the length check but before line 78 finds no latch: the
// wakeup is lost, and read() waits for a part that is already there, until the next part or a cancel.
// read()'s return value is not checked here (FindingStreamReadZeroTest checks it): the only failure this test can
// report is a read() that never returns.
//
// Collaborators: the fake FileLoadOperation of java-src/ (the download, serialised by its monitor the way the real one
// is by stageQueue) and the FileLoader stub that hands it to the stream.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.telegram.messenger.AnimatedFileDrawableStream
import org.telegram.messenger.FileLoadOperation
import org.telegram.messenger.FileLoader
import org.telegram.tgnet.TLRPC

class FindingStreamLostWakeupTest {
    private val operation = FileLoadOperation()
    private val stream: AnimatedFileDrawableStream

    init {
        FileLoader.streamOperation = operation
        stream = AnimatedFileDrawableStream(TLRPC.TL_document(), null, null, 0, false, 0, 0)
    }

    /** The decoder thread reads 8 bytes at offset 0; read() must return once they are downloaded. */
    @Operation fun read() {
        stream.read(0, 8)
    }

    /** The download's stage queue records the first 8 bytes of the file and tells the stream. */
    @Operation fun arrive() = operation.dataArrived(8)

    // The default specification (this class, run sequentially) would block in read() before arrive().
    class Spec {
        fun read() {}
        fun arrive() {}
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            sequentialSpecification = Spec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingStreamLostWakeupTest::read) }
                    thread { actor(FindingStreamLostWakeupTest::arrive) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

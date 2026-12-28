// Telegram-Android @4a0740dc — org.telegram.messenger.AnimatedFileDrawableStream (TMessagesProj/src/main/java/org/
// telegram/messenger/AnimatedFileDrawableStream.java): the bridge between the decoder thread of an animated file
// (GIF, video sticker, autoplaying video) and its download. read() asks the download how many bytes are there
// (line 65); if none, it creates a CountDownLatch in the plain field `countDownLatch` (line 78), checks the field
// (line 97) and reads it again to wait on it (line 99). The download's thread (Utilities.stageQueue) calls
// newDataAvailable() for every new part (FileLoadOperation.java:678, 687-693), which counts the latch down and sets
// the field to null (lines 180-183). When that happens between lines 97 and 99, read() calls await() on null; the
// NullPointerException is caught (line 105) and read() returns 0 bytes although the bytes have arrived.
// (This file was first run under the name FindingStreamLostWakeupTest; see RESULT.md, Notes.)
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

class FindingStreamReadZeroTest {
    private val operation = FileLoadOperation()
    private val stream: AnimatedFileDrawableStream

    init {
        FileLoader.streamOperation = operation
        stream = AnimatedFileDrawableStream(TLRPC.TL_document(), null, null, 0, false, 0, 0)
    }

    /** The decoder thread reads 8 bytes at offset 0; read() waits until they are downloaded and returns 8. */
    @Operation fun read(): Int = stream.read(0, 8)

    /** The download's stage queue records the first 8 bytes of the file and tells the stream. */
    @Operation fun arrive() = operation.dataArrived(8)

    // The default specification (this class, run sequentially) would block in read() before arrive(): the
    // specification of a blocking read is "returns the 8 bytes", in any order.
    class Spec {
        fun read(): Int = 8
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
                    thread { actor(FindingStreamReadZeroTest::read) }
                    thread { actor(FindingStreamReadZeroTest::arrive) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

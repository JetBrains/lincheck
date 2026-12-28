// okio-jvm 3.18.2 — okio.Pipe: a source and a sink joined by a buffer, all state guarded by one ReentrantLock.
// "Typically each is accessed by its own thread: a producer thread writes data to the sink and a consumer thread
// reads data from the source" (Pipe.kt:23-25); fold() "must not be called while concurrently accessing this
// pipe's source. It is safe, however, to call this while concurrently writing this pipe's sink" (Pipe.kt:166-167);
// cancel() "may be called by any thread at any time" (Pipe.kt:251-252).
//
// Only custom scenarios: a read() of an empty, open pipe blocks forever, and so would the sequential
// specification. Every scenario below keeps a byte in the buffer for each read, or cancels the pipe first.
// fold() racing with cancel() is left out: cancel() "fails in-flight operations" (Pipe.kt:242), so a fold
// that has already copied some bytes to its target and then throws is documented behaviour.
import okio.Buffer
import okio.Pipe
import okio.Sink
import okio.Timeout
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** The fold target: records the bytes written to it as decimal digits, and whether it was closed. */
class RecordingSink : Sink {
    private val timeout = Timeout()
    private var digits = 0L
    private var closed = false

    override fun write(source: Buffer, byteCount: Long) {
        repeat(byteCount.toInt()) { digits = digits * 10 + source.readByte() }
    }

    override fun flush() {}
    override fun timeout(): Timeout = timeout
    override fun close() { closed = true }

    fun content(): String = "$digits closed=$closed"
}

class PipeTest {
    private val pipe = Pipe(16)
    private val target = RecordingSink()

    @Operation(nonParallelGroup = "producer")
    fun write(b: Int) = pipe.sink.write(Buffer().writeByte(b), 1L)

    @Operation(nonParallelGroup = "producer")
    fun closeSink() = pipe.sink.close()

    /** Reads one byte; -1 at the end of the stream. */
    @Operation(nonParallelGroup = "consumer")
    fun read(): Int {
        val buffer = Buffer()
        return if (pipe.source.read(buffer, 1L) == -1L) -1 else buffer.readByte().toInt()
    }

    @Operation(nonParallelGroup = "consumer")
    fun closeSource() = pipe.source.close()

    @Operation(nonParallelGroup = "consumer")
    fun fold() = pipe.fold(target)

    @Operation
    fun cancel() = pipe.cancel()

    /** What reached the fold target; used after the parallel part only. */
    @Operation
    fun folded(): String = target.content()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // fold() while the producer keeps writing and then closes the sink.
            addCustomScenario {
                initial { actor(PipeTest::write, 1) }
                parallel {
                    thread { actor(PipeTest::write, 2); actor(PipeTest::closeSink) }
                    thread { actor(PipeTest::fold) }
                }
                post { actor(PipeTest::folded) }
            }
            // cancel() while the consumer reads two buffered bytes.
            addCustomScenario {
                initial { actor(PipeTest::write, 1); actor(PipeTest::write, 2) }
                parallel {
                    thread { actor(PipeTest::read); actor(PipeTest::read) }
                    thread { actor(PipeTest::cancel) }
                }
            }
            // The producer writes and closes while the consumer reads the buffered byte and closes the source.
            addCustomScenario {
                initial { actor(PipeTest::write, 1) }
                parallel {
                    thread { actor(PipeTest::write, 2); actor(PipeTest::closeSink) }
                    thread { actor(PipeTest::read); actor(PipeTest::closeSource) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// ktor-io 3.6.1 — io.ktor.utils.io.ByteChannel: the pipe between one writer and one reader.
// The writer fills a kotlinx-io Buffer of its own (`_writeBuffer`), `flushWriteBuffer` moves its segments into
// `flushBuffer` under a monitor and adds to the volatile `flushBufferSize`; the reader moves them on into its own
// Buffer (`_readBuffer`) under the same monitor. The kotlinx-io buffers and segments are plain objects:
// what makes the hand-over safe is the monitor and the volatile counter (ByteChannel.kt:110-142).
//
// Contract: ByteReadChannel "is a **single-reader channel**. Operations on this channel cannot be invoked
// concurrently." ByteWriteChannel "is a **single-writer channel**. Operations on this channel cannot be invoked
// concurrently, unless explicitly specified otherwise in the description. Exceptions are [close] and [flush]."
// ByteChannel itself: "Sequential (non-concurrent) byte channel implementation".
//
// The operations are the non-suspending parts of the public suspend functions:
//   writeByte = `writeBuffer.writeByte(value); flushIfNeeded()`        (ByteWriteChannelOperations.kt:18-21)
//   flush     = `flushWriteBuffer()`, then a wait only above 1 MiB      (ByteChannel.kt:120-129)
//   readByte  = `readBuffer`, `awaitContent()` if empty, `readByte()`   (ByteReadChannelOperations.kt:42-48)
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.InternalAPI
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Initializes the static state of ktor-io and kotlinx-io (segment pool, close tokens) before the checker starts. */
@OptIn(InternalAPI::class)
fun warmUpByteChannel() {
    val channel = ByteChannel()
    channel.writeBuffer.writeByte(1)
    channel.flushWriteBuffer()
    check(!channel.readBuffer.exhausted())
    check(!channel.isClosedForRead)
    channel.close()
    check(channel.isClosedForWrite)
}

// One writer thread and one reader thread, as the contract requires.
@OptIn(InternalAPI::class)
@Param(name = "byte", gen = IntGen::class, conf = "1:3")
class ByteChannelTest {
    private val channel = ByteChannel()

    @Operation(nonParallelGroup = "writer")
    fun write(@Param(name = "byte") b: Int): Boolean {
        if (channel.isClosedForWrite) return false
        channel.writeBuffer.writeByte(b.toByte())
        return true
    }

    @Operation(nonParallelGroup = "writer")
    fun flush() {
        channel.flushWriteBuffer()
    }

    @Operation(nonParallelGroup = "writer")
    fun close() {
        channel.close()
    }

    /** The next byte, or -1 if nothing has been flushed yet. */
    @Operation(nonParallelGroup = "reader")
    fun read(): Int {
        val buffer = channel.readBuffer
        return if (buffer.exhausted()) -1 else buffer.readByte().toInt()
    }

    @Operation(nonParallelGroup = "reader")
    fun isClosedForRead(): Boolean = channel.isClosedForRead

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 2
        }
    }
        // Two flushes race with two reads: every byte arrives once, in order.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread {
                            actor(ByteChannelTest::write, 1); actor(ByteChannelTest::flush)
                            actor(ByteChannelTest::write, 2); actor(ByteChannelTest::flush)
                        }
                        thread { actor(ByteChannelTest::read); actor(ByteChannelTest::read) }
                    }
                    post { actor(ByteChannelTest::read); actor(ByteChannelTest::read); actor(ByteChannelTest::read) }
                }
            }
        }
        // End of stream: the reader must not see "closed for read" before it has read the last byte.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ByteChannelTest::write, 1); actor(ByteChannelTest::close) }
                        thread {
                            actor(ByteChannelTest::isClosedForRead); actor(ByteChannelTest::read)
                            actor(ByteChannelTest::isClosedForRead)
                        }
                    }
                    post { actor(ByteChannelTest::read); actor(ByteChannelTest::isClosedForRead) }
                }
            }
        }

    @Test fun classic() { warmUpByteChannel(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpByteChannel(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpByteChannel(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// Candidate: the interface documents `flush` (and `close`) as the operations that MAY run concurrently with a
// write; ByteChannel.flushWriteBuffer reads and empties the writer's buffer without any synchronization with the
// writer (ByteChannel.kt:133 `_writeBuffer.exhausted()`, :136-137 inside the monitor that the writer never takes).
@OptIn(InternalAPI::class)
class FindingByteChannelConcurrentFlushTest {
    private val channel = ByteChannel()

    @Operation
    fun write(b: Int) {
        channel.writeBuffer.writeByte(b.toByte())
    }

    @Operation
    fun flush() {
        channel.flushWriteBuffer()
    }

    /** Everything that has been flushed, as decimal digits: 12 means the bytes 1 and 2. */
    @Operation
    fun readAll(): Int {
        var digits = 0
        while (true) {
            val buffer = channel.readBuffer
            if (buffer.exhausted()) return digits
            digits = digits * 10 + buffer.readByte()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingByteChannelConcurrentFlushTest::write, 1)
                        actor(FindingByteChannelConcurrentFlushTest::write, 2)
                    }
                    thread { actor(FindingByteChannelConcurrentFlushTest::flush) }
                }
                post {
                    actor(FindingByteChannelConcurrentFlushTest::flush)
                    actor(FindingByteChannelConcurrentFlushTest::readAll)
                }
            }
        }
    }

    @Test fun classic() { warmUpByteChannel(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpByteChannel(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpByteChannel(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

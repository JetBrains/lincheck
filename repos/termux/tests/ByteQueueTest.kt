// termux-app @29e2f153 — com.termux.terminal.ByteQueue, the bounded byte buffer between the pty threads and the
// main thread of a TerminalSession: linearizability of write / non-blocking read / close,
// one producer and one consumer, under the classic checker, SC and the relaxed JMM.
package com.termux.terminal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "A circular byte buffer allowing one producer and one consumer thread." (ByteQueue.java:3)
 *
 * Writes are in the "producer" group and reads in the "consumer" group. `close()` has no group: TerminalSession
 * calls it from the main thread (cleanupResources, TerminalSession.java:263-264), which is the producer of one
 * queue and the consumer of the other.
 * The queue has 8 slots and its head is moved to slot 7 before the scenario, so the second byte written wraps
 * around and a two-byte write is split by the end of the array. A scenario has at most 4 producer operations of
 * at most 2 bytes, so no write waits for space in any order, and reads use `block = false`: no operation blocks.
 */
class ByteQueueTest {
    private val q = ByteQueue(8).also {
        it.write(ByteArray(7), 0, 7)
        it.read(ByteArray(7), false)
    }

    @Operation(nonParallelGroup = "producer")
    fun write1(@Param(gen = IntGen::class, conf = "1:9") b: Int): Boolean =
        q.write(byteArrayOf(b.toByte()), 0, 1)

    @Operation(nonParallelGroup = "producer")
    fun write2(@Param(gen = IntGen::class, conf = "1:9") b: Int): Boolean =
        q.write(byteArrayOf(b.toByte(), (b + 10).toByte()), 0, 2)

    /** Non-blocking read into a buffer of [n] bytes: the bytes read, or the return code 0 (empty) / -1 (closed). */
    @Operation(nonParallelGroup = "consumer")
    fun read(@Param(gen = IntGen::class, conf = "1:3") n: Int): String {
        val buf = ByteArray(n)
        val r = q.read(buf, false)
        if (r <= 0) return "ret=$r"
        val sb = StringBuilder()
        for (i in 0 until r) {
            if (i > 0) sb.append(',')
            sb.append(buf[i].toInt())
        }
        return sb.toString()
    }

    @Operation
    fun close() = q.close()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 20
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A write split by the end of the array (slots 7 and 0), racing with two reads of different sizes.
            addCustomScenario {
                parallel {
                    thread { actor(ByteQueueTest::write2, 1); actor(ByteQueueTest::write1, 2) }
                    thread { actor(ByteQueueTest::read, 1); actor(ByteQueueTest::read, 3) }
                }
                post { actor(ByteQueueTest::read, 3) }
            }
            // Two-byte writes after the wrap, racing with reads that cross the end of the array.
            addCustomScenario {
                initial { actor(ByteQueueTest::write1, 1) }
                parallel {
                    thread { actor(ByteQueueTest::write2, 2); actor(ByteQueueTest::write2, 3) }
                    thread { actor(ByteQueueTest::read, 3); actor(ByteQueueTest::read, 2) }
                }
                post { actor(ByteQueueTest::read, 3) }
            }
            // close() by the consumer racing with the producer's writes.
            addCustomScenario {
                initial { actor(ByteQueueTest::write1, 1) }
                parallel {
                    thread { actor(ByteQueueTest::write2, 2); actor(ByteQueueTest::write1, 3) }
                    thread { actor(ByteQueueTest::read, 2); actor(ByteQueueTest::close) }
                }
                post { actor(ByteQueueTest::read, 3); actor(ByteQueueTest::write1, 4) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

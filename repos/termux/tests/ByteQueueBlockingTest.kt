// termux-app @29e2f153 — com.termux.terminal.ByteQueue: the blocking side (wait/notify) and close(),
// in the three ways TerminalSession uses a queue, as litmus programs whose every outcome is checked.
package com.termux.terminal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private fun appendBytes(sb: StringBuilder, buf: ByteArray, n: Int) {
    for (i in 0 until n) {
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(buf[i].toInt())
    }
}

/**
 * Handoff through a full queue: one write() of 5 bytes into a queue of 2 (it waits for space twice, ByteQueue.java:70-76)
 * against blocking reads into a 2-byte buffer (they wait for data, lines 21-31) until 5 bytes have arrived.
 * Expected: "1,2,3,4,5" and termination (a lost notify would leave both threads waiting).
 */
fun byteQueueHandoff(): String {
    val q = ByteQueue(2)
    val data = byteArrayOf(1, 2, 3, 4, 5)
    val got = StringBuilder()
    val producer = thread { q.write(data, 0, 5) }
    val consumer = thread {
        val buf = ByteArray(2)
        var total = 0
        while (total < 5) {
            val r = q.read(buf, true)
            if (r < 0) {
                got.append("|ret=").append(r)
                break
            }
            appendBytes(got, buf, r)
            total += r
        }
    }
    producer.join()
    consumer.join()
    return got.toString()
}

/**
 * mTerminalToProcessIOQueue: the main thread writes user input (TerminalSession.write, line 189) and later closes the
 * queue (cleanupResources, line 263); the TermSessionOutputWriter thread reads with block = true until -1
 * (lines 165-167). Here the main thread writes 3 bytes into a queue of 2, then closes.
 * Allowed: a non-empty prefix of "1,2,3" (read() returns -1 once closed and drops what is left, line 32), and
 * termination: the reader blocked on an empty queue must be woken by close().
 */
fun byteQueueWriterCloses(): String {
    val q = ByteQueue(2)
    val got = StringBuilder()
    val main = thread {
        q.write(byteArrayOf(1, 2, 3), 0, 3)
        q.close()
    }
    val outputWriter = thread {
        val buf = ByteArray(2)
        while (true) {
            val r = q.read(buf, true)
            if (r == -1) break
            appendBytes(got, buf, r)
        }
    }
    main.join()
    outputWriter.join()
    return got.toString()
}

/**
 * mProcessToTerminalIOQueue: the TermSessionInputReader thread writes process output with blocking writes until a
 * write returns false (line 144); the main thread reads with block = false (line 357) and then closes the queue
 * (line 264). Here the reader writes 3 bytes and then 1 byte into a queue of 2.
 * Allowed: the main thread gets a prefix of "1,2,3,4", and the reader terminates: a write blocked on a full queue
 * must be woken by close() and return false (lines 70-77).
 */
fun byteQueueReaderCloses(): String {
    val q = ByteQueue(2)
    val got = StringBuilder()
    val writes = StringBuilder()
    val inputReader = thread {
        if (q.write(byteArrayOf(1, 2, 3), 0, 3)) {
            writes.append('T')
            writes.append(if (q.write(byteArrayOf(4), 0, 1)) 'T' else 'F')
        } else {
            writes.append('F')
        }
    }
    val main = thread {
        val buf = ByteArray(4)
        val r = q.read(buf, false)
        if (r > 0) appendBytes(got, buf, r)
        q.close()
    }
    inputReader.join()
    main.join()
    return "$got|$writes"
}

private fun isPrefixOf(outcome: String, all: String): Boolean = all == outcome || all.startsWith("$outcome,")

private fun handoffOk(o: String) = o == "1,2,3,4,5"
private fun writerClosesOk(o: String) = o.isNotEmpty() && isPrefixOf(o, "1,2,3")
private fun readerClosesOk(o: String): Boolean {
    val bar = o.indexOf('|')
    val bytes = o.substring(0, bar)
    val writes = o.substring(bar + 1)
    return (bytes.isEmpty() || isPrefixOf(bytes, "1,2,3,4")) && (writes == "TT" || writes == "TF" || writes == "F")
}

class ByteQueueBlockingTest {
    private fun checkAll(model: Model) {
        val handoff = explore(model, invocations = 5_000) { byteQueueHandoff() }
        println("handoff: $handoff")
        val writerCloses = explore(model, invocations = 5_000) { byteQueueWriterCloses() }
        println("writerCloses: $writerCloses")
        val readerCloses = explore(model, invocations = 5_000) { byteQueueReaderCloses() }
        println("readerCloses: $readerCloses")
        for ((name, e, ok) in listOf(
            Triple("handoff", handoff, ::handoffOk),
            Triple("writerCloses", writerCloses, ::writerClosesOk),
            Triple("readerCloses", readerCloses, ::readerClosesOk),
        )) {
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exception, see above" }
            check(e.distinctValues.all(ok)) { "$name: unexpected outcomes ${e.distinctValues}" }
        }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(3_000) { val o = byteQueueHandoff(); check(handoffOk(o)) { "handoff: $o" } }
        Lincheck.runConcurrentTest(3_000) { val o = byteQueueWriterCloses(); check(writerClosesOk(o)) { "writerCloses: $o" } }
        Lincheck.runConcurrentTest(3_000) { val o = byteQueueReaderCloses(); check(readerClosesOk(o)) { "readerCloses: $o" } }
    }

    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}

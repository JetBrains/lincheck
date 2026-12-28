// Mindustry @19a0f40d — Streamable.IncrementalStream: "Stream that has one thread write to an internal buffer, and
// another thread read from it" (Streamable.java:85). The writer (the main thread, Net.handleClientReceived) adds
// chunks and then calls finish() or close(); the reader (the asset-loading thread, NetClient.java:199-203) reads.
// The chunks travel through a LinkedBlockingQueue; isClosed and isFinished are volatile (lines 89-90).
// Litmus form: explore() collects every outcome of one writer and one reader; the classic method runs the same
// programs under the classic checker. The test lives in package mindustry.net because the class is package-private.
package mindustry.net

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.nio.channels.ClosedChannelException
import kotlin.concurrent.thread

/** One read(): the byte, -1 for the end of the stream, C for the ClosedChannelException of a closed stream. */
private fun readOne(s: Streamable.IncrementalStream): String =
    try {
        s.read().toString()
    } catch (e: ClosedChannelException) {
        "C"
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

/**
 * The writer adds a one-byte chunk and finishes; the reader reads twice. finish() "allows the stream to finish reading
 * whatever it's reading, but if it tries to read more, it will throw EOF" (line 145): only "1,-1" is allowed.
 */
fun incrementalFinish(): String {
    val s = Streamable.IncrementalStream()
    var a = ""
    var b = ""
    val w = thread { s.add(byteArrayOf(1)); s.finish() }
    val r = thread { a = readOne(s); b = readOne(s) }
    w.join()
    r.join()
    return "$a,$b"
}

/**
 * The writer adds a chunk and closes the stream; the reader reads twice. close() "immediately stops all reading and
 * makes subsequent reads throw a special ClosedChannelException" (line 151): allowed are "1,C" and "C,C".
 */
fun incrementalClose(): String {
    val s = Streamable.IncrementalStream()
    var a = ""
    var b = ""
    val w = thread { s.add(byteArrayOf(1)); s.close() }
    val r = thread { a = readOne(s); b = readOne(s) }
    w.join()
    r.join()
    return "$a,$b"
}

fun requireFinishAllowed(o: String): String {
    if (o != "1,-1") throw IllegalStateException("finish: outcome outside the specification: $o")
    return o
}

fun requireCloseAllowed(o: String): String {
    if (o != "1,C" && o != "C,C") throw IllegalStateException("close: outcome outside the specification: $o")
    return o
}

class IncrementalStreamTest {
    private fun exploreAll(model: Model) {
        val clo = explore(model, invocations = 3000) { incrementalClose() }
        println("== close under $model")
        println(clo)
        println(clo.stats)
        val fin = explore(model, invocations = 3000) { incrementalFinish() }
        println("== finish under $model")
        println(fin)
        println(fin.stats)
        val badFin = fin.distinctValues.filter { it != "1,-1" }
        val badClo = clo.distinctValues.filter { it != "1,C" && it != "C,C" }
        if (badFin.isNotEmpty()) {
            println("== first execution outside the specification (finish) under $model")
            println(explore(model, invocations = 3000, stopOnException = true) { requireFinishAllowed(incrementalFinish()) })
        }
        if (badClo.isNotEmpty()) {
            println("== first execution outside the specification (close) under $model")
            println(explore(model, invocations = 3000, stopOnException = true) { requireCloseAllowed(incrementalClose()) })
        }
        check(fin.failure == null && clo.failure == null && fin.exceptions.isEmpty() && clo.exceptions.isEmpty() &&
            badFin.isEmpty() && badClo.isEmpty()) { "outcomes outside the specification under $model: $badFin $badClo" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(2000) { requireFinishAllowed(incrementalFinish()) }
        Lincheck.runConcurrentTest(2000) { requireCloseAllowed(incrementalClose()) }
    }

    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        // Warm-up outside the checkers (loads every class); its outcome is not checked.
        init {
            incrementalFinish()
            incrementalClose()
        }
    }
}

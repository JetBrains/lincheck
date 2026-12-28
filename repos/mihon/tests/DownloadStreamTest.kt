// mihon @ 2cf5477 — DownloadStream (eu.kanade.tachiyomi.ui.reader.model.DownloadStream): a download's bytes as they
// arrive, for one reader (class KDoc, DownloadStream.kt:6-9). The download thread appends and finishes; the stream
// decoder reads on another thread, blocking in read() (lines 97-108, synchronized + wait/notifyAll on one monitor).
// Reader.await(min, timeoutMs) is left out: it is a timed Object.wait (a tool gap, repos/gkd ToolGapTimedWaitTest).
//
// Program "stream": the writer appends [1, 2], then [3] (from offset 1 of [9, 3]), then finish(); the reader reads with
// a 2-byte buffer until -1. Expected in every execution: "123 ended".
// Program "close": the reader reads one byte, closes the reader ("Closing it drops what's kept"), then checks
// available() and read() again; the writer appends [1], [2] and finishes ("[append] never throws, so the download
// itself carries on"). Expected in every execution: "1 0 IOException | writer ok".
import eu.kanade.tachiyomi.ui.reader.model.DownloadStream
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.IOException

class StreamWriter(private val s: DownloadStream) : Runnable {
    @Volatile var out = "writer pending"
    override fun run() {
        out = try {
            s.append(byteArrayOf(1, 2), 0, 2)
            s.append(byteArrayOf(9, 3), 1, 1)
            s.finish()
            "writer ok"
        } catch (e: Throwable) {
            "writer " + e.javaClass.simpleName
        }
    }
}

class StreamReader(private val s: DownloadStream) : Runnable {
    @Volatile var out = "reader pending"
    override fun run() {
        out = try {
            val r = s.reader()
            val buf = ByteArray(2)
            val sb = StringBuilder()
            while (true) {
                val n = r.read(buf, 0, 2)
                if (n < 0) break
                var i = 0
                while (i < n) { sb.append(buf[i].toInt()); i++ }
            }
            sb.append(if (r.ended) " ended" else " not-ended")
            sb.toString()
        } catch (e: IOException) {
            "IOException"
        }
    }
}

class SmallWriter(private val s: DownloadStream) : Runnable {
    @Volatile var out = "writer pending"
    override fun run() {
        out = try {
            s.append(byteArrayOf(1), 0, 1)
            s.append(byteArrayOf(2), 0, 1)
            s.finish()
            "writer ok"
        } catch (e: Throwable) {
            "writer " + e.javaClass.simpleName
        }
    }
}

class ClosingReader(private val s: DownloadStream) : Runnable {
    @Volatile var out = "reader pending"
    override fun run() {
        out = try {
            val r = s.reader()
            val first = r.read()
            r.close()
            val available = r.available()
            val after = try { "read " + r.read() } catch (e: IOException) { "IOException" }
            "$first $available $after"
        } catch (e: IOException) {
            "IOException before close"
        }
    }
}

fun streamProgram(): String {
    val s = DownloadStream()
    val w = StreamWriter(s)
    val r = StreamReader(s)
    val tw = Thread(w)
    val tr = Thread(r)
    tw.start(); tr.start()
    tw.join(); tr.join()
    return r.out + " | " + w.out
}

fun closeProgram(): String {
    val s = DownloadStream()
    val w = SmallWriter(s)
    val r = ClosingReader(s)
    val tw = Thread(w)
    val tr = Thread(r)
    tw.start(); tr.start()
    tw.join(); tr.join()
    return r.out + " | " + w.out
}

const val STREAM_EXPECTED = "123 ended | writer ok"
const val CLOSE_EXPECTED = "1 0 IOException | writer ok"

class DownloadStreamTest {
    private fun verify(label: String, e: Exploration<String>, expected: String) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.exhausted) { "$label: not exhausted" }
        check(e.distinctValues == setOf(expected)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(1000) {
        val a = streamProgram()
        check(a == STREAM_EXPECTED) { "stream: $a" }
        val b = closeProgram()
        check(b == CLOSE_EXPECTED) { "close: $b" }
    }

    @Test fun sc() {
        verify("sc stream", explore(Model.SC, invocations = 5000) { streamProgram() }, STREAM_EXPECTED)
        verify("sc close", explore(Model.SC, invocations = 5000) { closeProgram() }, CLOSE_EXPECTED)
    }

    @Test fun jmm() {
        verify("jmm stream", explore(Model.JMM, invocations = 5000) { streamProgram() }, STREAM_EXPECTED)
        verify("jmm close", explore(Model.JMM, invocations = 5000) { closeProgram() }, CLOSE_EXPECTED)
    }

    companion object {
        // Loads and initialises the classes once, outside the model checker.
        init {
            check(streamProgram() == STREAM_EXPECTED)
            check(closeProgram() == CLOSE_EXPECTED)
        }
    }
}

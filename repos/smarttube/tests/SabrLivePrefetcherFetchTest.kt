// SmartTube @d0f199ee — SabrLivePrefetcher (exoplayer-amzn-2.10.6/library/sabr, SmartTube's own SABR code): the handoff of a
// live segment fetched ahead, from the prefetch thread (Fetch.load, lines 196-229) to the player's chunk-loading thread
// (PrefetchedDataSource.open/read, lines 338-367, which waits in Fetch.await, lines 235-246).
// Class Javadoc (lines 35-37): "A response fetched ahead is the one the player's own request for that segment gets: it's read
// from memory then, not asked again. ... Asked for on the playback thread, and on a seek's chunk's loading thread".
// Fetch.await's contract (line 232): "@return the response, null when it failed or didn't come in time"; PrefetchedDataSource
// (line 316): "Reads the response asked for ahead, else (it failed, or didn't come in time) asks upstream".
// prefetch()/dataSourceFor()/clear() are not driven here: prefetch() hands every Fetch to a static ThreadPoolExecutor
// (lines 72, 142, 167-177), a thread pool the test cannot control.
package com.google.android.exoplayer2.source.sabr

import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.upstream.DataSource
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.TransferListener
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** What the server sends: fixed bytes, or a refused request. */
class BytesSource(private val bytes: ByteArray, private val failOpen: Boolean = false) : DataSource {
    private var pos = 0
    override fun addTransferListener(transferListener: TransferListener) {}
    override fun open(dataSpec: DataSpec): Long {
        if (failOpen) throw IOException("refused")
        pos = 0
        return bytes.size.toLong()
    }
    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (pos >= bytes.size) return C.RESULT_END_OF_INPUT
        val n = if (readLength < bytes.size - pos) readLength else bytes.size - pos
        System.arraycopy(bytes, pos, buffer, offset, n)
        pos += n
        return n
    }
    override fun getUri(): Uri? = null
    override fun close() {}
}

private fun readAll(ds: DataSource): String {
    val buf = ByteArray(2)
    val sb = StringBuilder()
    while (true) {
        val n = ds.read(buf, 0, 2)
        if (n == C.RESULT_END_OF_INPUT) break
        for (i in 0 until n) sb.append(buf[i].toInt())
    }
    return sb.toString()
}

private const val SEGMENT_URL = "https://rr1---sn-ab5l6nrk.googlevideo.com/videoplayback"

/**
 * The prefetch thread loads segment 7 (3 bytes) while the player's request for it opens a PrefetchedDataSource and reads it.
 * Allowed: "123" (the prefetched bytes) or "9" (upstream's, when the 10 s wait of Fetch.await timed out). Not allowed: a
 * partial or empty response, an exception.
 */
fun prefetchHandoff(): String {
    val fetch = SabrLivePrefetcher.Fetch(7L)
    val spec = DataSpec(Uri.parse(SEGMENT_URL))
    val got = arrayOfNulls<String>(1)
    val prefetchThread = thread { fetch.load(BytesSource(byteArrayOf(1, 2, 3)), spec, 1024, Runnable {}) }
    val loadingThread = thread {
        val ds = SabrLivePrefetcher.PrefetchedDataSource(fetch, BytesSource(byteArrayOf(9)))
        ds.open(spec)
        got[0] = readAll(ds)
        ds.close()
    }
    prefetchThread.join()
    loadingThread.join()
    return got[0] ?: "null"
}

/**
 * The response is a burst (more than maxBytes = 2): Fetch.load runs onBurst (in the app it pauses prefetching, line 143) and
 * fails (lines 208-211). The player must ask upstream: "9|B" (B: onBurst ran). Anything else is a violation.
 */
fun prefetchBurst(): String {
    val fetch = SabrLivePrefetcher.Fetch(7L)
    val spec = DataSpec(Uri.parse(SEGMENT_URL))
    val got = arrayOfNulls<String>(1)
    val burst = AtomicBoolean()
    val prefetchThread = thread { fetch.load(BytesSource(byteArrayOf(1, 2, 3)), spec, 2, Runnable { burst.set(true) }) }
    val loadingThread = thread {
        val ds = SabrLivePrefetcher.PrefetchedDataSource(fetch, BytesSource(byteArrayOf(9)))
        ds.open(spec)
        got[0] = readAll(ds)
        ds.close()
    }
    prefetchThread.join()
    loadingThread.join()
    return (got[0] ?: "null") + "|" + (if (burst.get()) "B" else "-")
}

/** The request asked for ahead is refused (open throws): the player must ask upstream, "9". */
fun prefetchError(): String {
    val fetch = SabrLivePrefetcher.Fetch(7L)
    val spec = DataSpec(Uri.parse(SEGMENT_URL))
    val got = arrayOfNulls<String>(1)
    val prefetchThread = thread { fetch.load(BytesSource(byteArrayOf(1, 2, 3), failOpen = true), spec, 1024, Runnable {}) }
    val loadingThread = thread {
        val ds = SabrLivePrefetcher.PrefetchedDataSource(fetch, BytesSource(byteArrayOf(9)))
        ds.open(spec)
        got[0] = readAll(ds)
        ds.close()
    }
    prefetchThread.join()
    loadingThread.join()
    return got[0] ?: "null"
}

/**
 * Runs SabrLivePrefetcher's static initializer (it builds the static executor, without starting a thread) before any checker
 * starts: Fetch.load's log line reads SabrLivePrefetcher.TAG, which would otherwise initialize the class inside the first
 * explored execution.
 */
fun initPrefetcherClasses() {
    SabrLivePrefetcher.getMaxResponseBytes(0, 0L, 1)
}

private fun handoffOk(o: String) = o == "123" || o == "9"
private fun burstOk(o: String) = o == "9|B"
private fun errorOk(o: String) = o == "9"

class SabrLivePrefetcherFetchTest {
    // Budgets: an execution of these programs costs about 0.3-1 s under sc/jmm (Fetch.load allocates a 32 KiB read buffer;
    // the failure paths build exceptions), see out/logs/ProbeTest.prefetcher.log. The explorations are therefore samples:
    // their stats line says whether they were exhausted.
    private fun checkAll(model: Model) {
        initPrefetcherClasses()
        val handoff = explore(model, invocations = 100) { prefetchHandoff() }
        println("handoff: $handoff")
        val burst = explore(model, invocations = 15) { prefetchBurst() }
        println("burst: $burst")
        val error = explore(model, invocations = 15) { prefetchError() }
        println("error: $error")
        for ((name, e, ok) in listOf(
            Triple("handoff", handoff, ::handoffOk),
            Triple("burst", burst, ::burstOk),
            Triple("error", error, ::errorOk),
        )) {
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exception, see above" }
            check(e.values.isNotEmpty()) { "$name: no execution completed" }
            check(e.distinctValues.all(ok)) { "$name: unexpected outcomes ${e.distinctValues}" }
        }
    }

    @Test fun classic() {
        initPrefetcherClasses()
        Lincheck.runConcurrentTest(100) { val o = prefetchHandoff(); check(handoffOk(o)) { "handoff: $o" } }
        Lincheck.runConcurrentTest(100) { val o = prefetchBurst(); check(burstOk(o)) { "burst: $o" } }
        Lincheck.runConcurrentTest(100) { val o = prefetchError(); check(errorOk(o)) { "error: $o" } }
    }

    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}

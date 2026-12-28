// shadowsocks-android @ae28fd91 — litmus programs for com.github.shadowsocks.bg.TrafficMonitor (upstream, unmodified,
// compiled from kotlin-src/ with the stubs listed in RESULT.md).
//
// TrafficMonitor starts its own listener thread (TrafficMonitor.kt:36-56). For every connection of ss-local, which
// reports its traffic totals every 500 ms as 16 bytes (tx, rx), that thread runs acceptInternal: it stores the new
// totals into the plain fields of `current` and sets the plain flag `dirty` (lines 47-54). The service's main thread
// polls with requestUpdate (BaseService.kt:150): if `dirty` is set it copies `current` into `out` and clears `dirty`
// (lines 70-76). When the service stops, ProxyInstance.shutdown calls thread.shutdown(scope), which returns at once,
// and then persistStats (ProxyInstance.kt:139-142), which adds `current` to the profile's totals (lines 97-100).
// No lock, volatile or atomic orders any of these accesses.
//
// In the programs below, the real listener thread handles one report delivered through the stub server socket
// (java-src/android/net/LocalServerSocket.java), while the program's own thread plays the service's main thread.
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.SystemClock
import com.github.shadowsocks.bg.TrafficMonitor
import com.github.shadowsocks.database.Profile
import com.github.shadowsocks.database.ProfileManager
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * A connection from ss-local that carries one stat report: tx and rx as little-endian longs (TrafficMonitor.kt:38-46).
 */
class StatReport(tx: Long, rx: Long) : LocalSocket() {
    private val bytes = ByteArray(16)
    private val lock = java.lang.Object()
    private var closed = false

    init {
        require(tx in 0..127 && rx in 0..127)
        bytes[0] = tx.toByte()
        bytes[8] = rx.toByte()
    }

    override fun getInputStream(): InputStream = ByteArrayInputStream(bytes)

    /** LocalSocketListener.accept closes the connection once acceptInternal has returned (LocalSocketListener.kt:52). */
    override fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    /** Waits until the listener thread has handled the report. */
    fun awaitHandled() = synchronized(lock) {
        while (!closed) lock.wait()
    }
}

/** One requestUpdate() at time [at]: the totals it reports and whether it reports a change, as "tx,rx,updated". */
private fun TrafficMonitor.poll(at: Long): String {
    SystemClock.huntSet(at)
    val (stats, updated) = requestUpdate()
    return "${stats.txTotal},${stats.rxTotal},$updated"
}

/**
 * The service polls the monitor while the listener thread handles one report (tx, rx) of ss-local,
 * then polls again once the report has been handled. Returns "<first poll> / <second poll>".
 *
 * @param overlap false for the control: the first poll comes after the report has been handled.
 */
fun pollDuringReport(tx: Long, rx: Long, overlap: Boolean): String {
    LocalServerSocket.huntReset()
    val monitor = TrafficMonitor(File("/nonexistent/stat_main"))       // starts the listener thread, which waits in accept()
    val report = StatReport(tx, rx)
    LocalServerSocket.huntConnect(report, monitor.thread)  // ss-local connects once the monitor exists (ProxyInstance.kt:76, 127)
    if (!overlap) report.awaitHandled()
    val first = monitor.poll(500)
    report.awaitHandled()
    val second = monitor.poll(1000)
    return "$first / $second"
}

/**
 * The service stops while the listener thread handles one report (5, 7) of ss-local: ProxyInstance.shutdown calls
 * thread.shutdown(scope), which does not wait for the listener (LocalSocketListener.kt:69-81), and then persistStats
 * (ProxyInstance.kt:140-141). The profile had 100 bytes sent and 200 received before this session.
 * Returns the profile's totals "tx,rx" once the report has been handled.
 *
 * thread.shutdown(scope) itself is left out: it clears the volatile `running` flag, which the listener reads only
 * between connections (LocalSocketListener.kt:56), shuts the server socket down, which does not affect a connection
 * already accepted, and launches a coroutine that waits for the listener's end, which persistStats does not await.
 *
 * @param overlap false for the control: the stop comes after the report has been handled.
 */
fun persistDuringReport(overlap: Boolean): String {
    LocalServerSocket.huntReset()
    ProfileManager.huntReset(Profile(id = 2, tx = 100, rx = 200))
    val monitor = TrafficMonitor(File("/nonexistent/stat_main"))
    val report = StatReport(5, 7)
    LocalServerSocket.huntConnect(report, monitor.thread)
    if (!overlap) report.awaitHandled()
    monitor.persistStats(2)
    report.awaitHandled()
    val profile = ProfileManager.getProfile(2)!!
    return "${profile.tx},${profile.rx}"
}

/**
 * Runs [program] once on real threads, outside the checkers, so that every class is loaded before they run.
 * The listener thread that TrafficMonitor starts never ends (it waits in accept()); started from a daemon thread,
 * it is a daemon too.
 */
fun warmUp(program: () -> String): String {
    var result = ""
    thread(isDaemon = true) { result = program() }.join()
    return result
}

/** Upper bound of explored executions: the relaxed model has many more executions per program than SC. */
fun cap(model: org.jetbrains.lincheck.jmmhunt.Model): Int =
    if (model == org.jetbrains.lincheck.jmmhunt.Model.JMM) 3_000 else 20_000

/** Prints one exploration as soon as it has finished, with its statistics and duration. */
fun <T> show(label: String, e: org.jetbrains.lincheck.jmmhunt.Exploration<T>, startNanos: Long): org.jetbrains.lincheck.jmmhunt.Exploration<T> {
    println("$label (${(System.nanoTime() - startNanos) / 1_000_000} ms): $e")
    println("$label stats: ${e.stats}")
    return e
}

/**
 * Fails unless the witness search found nothing, the overlapping program stayed within [allowed]
 * and, when it ran, the control gave [controlOutcome] only.
 */
fun <T> verifyExplorations(
    witness: org.jetbrains.lincheck.jmmhunt.Exploration<T>,
    overlap: org.jetbrains.lincheck.jmmhunt.Exploration<T>,
    allowed: Set<T>,
    control: org.jetbrains.lincheck.jmmhunt.Exploration<T>?,
    controlOutcome: T,
) {
    if (control != null) {
        check(control.exhausted && control.failure == null && control.exceptions.isEmpty() &&
            control.values.isNotEmpty() && control.distinctValues == setOf(controlOutcome)) { "control: unexpected result" }
    }
    check(witness.failure == null && witness.exceptions.isEmpty()) { "witness search: an outcome outside $allowed, see above" }
    check(overlap.failure == null && overlap.exceptions.isEmpty() && overlap.values.isNotEmpty()) {
        "overlap: checker failure or exception, see above"
    }
    check(allowed.containsAll(overlap.distinctValues)) { "overlap: outcomes ${overlap.distinctValues - allowed}" }
}

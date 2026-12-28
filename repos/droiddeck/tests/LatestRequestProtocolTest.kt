// DroidDeck @0b822d4f — com.droiddeck.launcher.session.LatestRequestCoordinator, used the way the app uses it.
//
// SessionActivity.refreshDrawerGameProfile (SessionActivity.kt:2660-2679) submits a refresh; only when submit()
// answers true does it start the drain thread, which loops `takeLatest()` until it returns null. The worker's
// results are applied only while isLatest() still holds (line 2673).
// Litmus: two threads request refreshes (2 then 3, and 4); each drains inline when submit() says so
// (inline draining is equivalent to the app's new thread: Thread.start orders the submit before the drain).
// Invariants checked on every execution:
//  - at most one worker holds a request at a time (`overlap=false`);
//  - the last request processed is the latest one submitted (`last-is-latest=true`): no request is lost;
//  - afterwards a new request starts a new worker (`restart=true`): no worker turn is left open.
// The processed requests go into a plain ArrayList: the coordinator's monitor is the only thing that orders the
// two workers' appends, so a missing happens-before edge would also show up as a lost entry.
import com.droiddeck.launcher.session.LatestRequestCoordinator
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val PROTOCOL_OK = "last-is-latest=true restart=true overlap=false"

private class ProtocolRun {
    val c = LatestRequestCoordinator<Int>()
    val busy = AtomicInteger()
    val overlap = AtomicBoolean(false)
    val processed = ArrayList<LatestRequestCoordinator.Request<Int>>()

    fun request(v: Int) {
        if (!c.submit(v)) return
        var r = c.takeLatest()
        while (r != null) {
            if (busy.incrementAndGet() != 1) overlap.set(true)
            processed.add(r)
            busy.decrementAndGet()
            r = c.takeLatest()
        }
    }
}

fun latestRequestProtocol(): String {
    val run = ProtocolRun()
    val other = thread { run.request(2); run.request(3) }
    run.request(4)
    other.join()
    val seen = run.processed.joinToString(" ") { "g${it.generation}:${it.value}" }
    val last = run.processed.lastOrNull()
    val lastIsLatest = last != null && run.c.isLatest(last)
    val restart = run.c.submit(5)
    return "[$seen] last-is-latest=$lastIsLatest restart=$restart overlap=${run.overlap.get()}"
}

class LatestRequestProtocolTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues.all { it.endsWith(PROTOCOL_OK) }) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun litmus(): String {
        val seen = latestRequestProtocol()
        check(seen.endsWith(PROTOCOL_OK)) { "outcome $seen" }
        return seen
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 5000, stopOnException = true) { litmus() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 5000, stopOnException = true) { litmus() })
    @Test fun classic() = Lincheck.runConcurrentTest(2000) { litmus() }

    companion object {
        init {
            latestRequestProtocol() // loads every class outside the checker
        }
    }
}

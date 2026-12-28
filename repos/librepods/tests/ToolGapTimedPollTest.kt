// Checker probe, no library code: the request/response handoff of ATTManagerv2 (ATTManager.kt:202-210) reduced to a
// timed LinkedBlockingQueue.poll that another thread satisfies. ATTConcurrentReadsTest "hung" under sc and jmm in its
// first execution (about 11,000 events, no thread dump); this asks whether the timed poll alone does that.
// Expected: the consumer gets 7 (null would be a timeout, which needs 2 s of real time).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

fun timedPoll(): String {
    val q = LinkedBlockingQueue<Int>()
    var got: Int? = null
    val consumer = thread { got = q.poll(2000, TimeUnit.MILLISECONDS) }
    q.offer(7)
    consumer.join()
    return "got=$got"
}

class ToolGapTimedPollTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(setOf("got=7", "got=null").containsAll(e.distinctValues)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 500) { timedPoll() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 500) { timedPoll() })
    @Test fun classic() = Lincheck.runConcurrentTest(500) { check(timedPoll() == "got=7") }

    companion object {
        init {
            timedPoll() // loads every class outside the checker
        }
    }
}

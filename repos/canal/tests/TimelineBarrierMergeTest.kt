// alibaba/canal 1.1.8 — TimelineBarrier, the timestamp merge of GroupEventSink (one parser per database of a group,
// each blocking in await(event) until its event is the oldest of the group): the race of FindingTimelineBarrierTest
// from the start, both parsers' first events included. Inconclusive (see RESULT.md): classic did not reach the race
// in 2000 executions, sc found every execution inconsistent, jmm timed out. The finding test starts from the state
// this program reaches after the first events.
//
// await() runs single(timestamp) under the barrier's lock (TimelineBarrier.java:50-51), and single() checks
// lastTimestamps.size() >= groupSize (line 129) and then takes lastTimestamps.peek() as the threshold (line 131).
// clear(event), which a parser calls after its event has passed (GroupEventSink.java:63), removes the timestamp
// without the lock (line 83). A clear between the size check and the peek leaves only the caller's own timestamp:
// it becomes the threshold, and the caller passes.
//
// Litmus: a group of two. Parser A sinks events at 1005, 1006 and 1007, parser B at 1005 and 1007, as
// GroupEventSink.doSink does with filterTransactionEntry = true (await, sink, clear: lines 52-54, 63). The last
// event of each parser stays in the barrier (no clear), so whichever parser finishes first leaves the other one a
// partner and every execution terminates. The program returns how many of A's events had passed when B's 1007
// passed. B's 1007 may pass only when A's timestamp after 1006 (1007) is in the barrier, i.e. after A's 1005 and
// 1006 passed: expected 2.
import com.alibaba.otter.canal.sink.entry.group.TimelineBarrier
import com.alibaba.otter.canal.store.model.Event
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** An event with execution time [ts]: the only field TimelineBarrier reads (line 142). */
fun timedEvent(ts: Long): Event {
    val e = Event()
    e.executeTime = ts
    return e
}

/** The objects the two parsers share. Timestamps above 127, so that boxing allocates (no Long cache). */
class MergeState(val barrier: TimelineBarrier) {
    val aPassed = AtomicInteger()
    val seenByB = AtomicInteger(-1)
}

class ParserA(private val s: MergeState) : Runnable {
    override fun run() {
        val e5 = timedEvent(1005); s.barrier.await(e5); s.aPassed.incrementAndGet(); s.barrier.clear(e5)
        val e6 = timedEvent(1006); s.barrier.await(e6); s.aPassed.incrementAndGet(); s.barrier.clear(e6)
        s.barrier.await(timedEvent(1007))
    }
}

class ParserB(private val s: MergeState) : Runnable {
    override fun run() {
        val e5 = timedEvent(1005); s.barrier.await(e5); s.barrier.clear(e5)
        s.barrier.await(timedEvent(1007)); s.seenByB.set(s.aPassed.get())
    }
}

fun mergeProgram(): Int {
    val s = MergeState(TimelineBarrier(2))
    val a = Thread(ParserA(s))
    val b = Thread(ParserB(s))
    a.start(); b.start()
    a.join(); b.join()
    return s.seenByB.get()
}

class TimelineBarrierMergeTest {
    private fun verify(label: String, e: Exploration<Int>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(2)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 3000) { mergeProgram() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 3000) { mergeProgram() })

    @Test fun classic() = Lincheck.runConcurrentTest(2000) {
        val seen = mergeProgram()
        check(seen == 2) { "B's event 1007 passed when only $seen of A's events (1005, 1006) had passed" }
    }

    companion object {
        init {
            // Loads every class of the program outside the checker (real threads; terminates in every order).
            check(mergeProgram() in 1..2)
        }
    }
}

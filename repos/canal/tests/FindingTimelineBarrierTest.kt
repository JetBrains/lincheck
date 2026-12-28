// alibaba/canal 1.1.8 — TimelineBarrier, the timestamp merge of GroupEventSink (one parser per database of a group,
// each blocking in await(event) until its event is the oldest of the group): an event passes while the other
// parser has no timestamp in the barrier, before an older event of that parser.
//
// await() runs single(timestamp) under the barrier's lock (TimelineBarrier.java:50-51), and single() checks
// lastTimestamps.size() >= groupSize (line 129) and then takes lastTimestamps.peek() as the threshold (line 131).
// clear(event), which a parser calls after its event has passed (GroupEventSink.java:63), removes the timestamp
// without the lock (line 83). A clear between the size check and the peek leaves only the caller's own timestamp:
// it becomes the threshold, and the caller passes.
//
// Litmus, a group of two, from the state the parsers reach when both events at 1005 have passed and B has cleared
// its own (TimelineBarrierMergeTest runs the same race from the start): lastTimestamps = {1005}, A's timestamp.
// Only the protected queue is filled; await, single, clear and isPermit are the library's.
//
// Parser A clears its 1005, then sinks 1006 (cleared) and 1007 (kept); parser B sinks 1007 (kept). The program
// returns how many of A's events had passed when B's 1007 passed: B's 1007 may pass only when A's 1007 is in the
// barrier, i.e. after A's 1006 passed: expected 1. B passing while A has no timestamp in the barrier gives 0.
import com.alibaba.otter.canal.sink.entry.group.TimelineBarrier
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A group-of-two barrier in the state after both events at 1005 passed and B cleared its own. */
class BarrierAfterFirstEvents : TimelineBarrier(2) {
    init { lastTimestamps.add(1005L) }
}

class PresetParserA(private val s: MergeState) : Runnable {
    override fun run() {
        s.barrier.clear(timedEvent(1005))
        val e6 = timedEvent(1006); s.barrier.await(e6); s.aPassed.incrementAndGet(); s.barrier.clear(e6)
        s.barrier.await(timedEvent(1007))
    }
}

class PresetParserB(private val s: MergeState) : Runnable {
    override fun run() {
        s.barrier.await(timedEvent(1007)); s.seenByB.set(s.aPassed.get())
    }
}

fun presetProgram(): Int {
    val s = MergeState(BarrierAfterFirstEvents())
    val a = Thread(PresetParserA(s))
    val b = Thread(PresetParserB(s))
    a.start(); b.start()
    a.join(); b.join()
    return s.seenByB.get()
}

class FindingTimelineBarrierTest {
    private fun verify(label: String, e: Exploration<Int>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(1)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 3000) { presetProgram() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 3000) { presetProgram() })

    @Test fun classic() = Lincheck.runConcurrentTest(2000) {
        val seen = presetProgram()
        check(seen == 1) { "B's event 1007 passed when $seen of A's events after 1005 had passed (A had no timestamp in the barrier)" }
    }

    companion object {
        init {
            check(presetProgram() in 0..1)
        }
    }
}

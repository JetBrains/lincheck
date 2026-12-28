// Verifier's real-thread run of F1 (no Lincheck): the two TimelineBarrier programs of the agent, each run many
// times on plain JVM threads, counting the outcomes.
//   natural — TimelineBarrierMergeTest's program from an empty barrier (A: 1005, 1006, 1007; B: 1005, 1007);
//             correct outcome 2 (A's 1005 and 1006 passed before B's 1007).
//   preset  — FindingTimelineBarrierTest's program from the state after the first events (lastTimestamps = {1005});
//             correct outcome 1 (A's 1006 passed before B's 1007).
// Any other outcome is B's 1007 passing ahead of an older event of A. Each program runs until 20 such outcomes,
// or for 100 s (natural) / 40 s (preset). The method fails when one is seen.
import com.alibaba.otter.canal.sink.entry.group.TimelineBarrier
import org.junit.Test

class VerifyTimelineBarrierThreadsTest {
    private fun runOnce(s: MergeState, a: Runnable, b: Runnable): Int {
        val ta = Thread(a)
        val tb = Thread(b)
        ta.isDaemon = true
        tb.isDaemon = true
        ta.start(); tb.start()
        ta.join(5_000); tb.join(5_000)
        if (ta.isAlive || tb.isAlive) return -100 // did not terminate within 5 s
        return s.seenByB.get()
    }

    private fun stress(name: String, correct: Int, millis: Long, maxRuns: Int, one: () -> Int): Int {
        val counts = sortedMapOf<Int, Int>()
        val deadline = System.currentTimeMillis() + millis
        var runs = 0
        while (runs < maxRuns && System.currentTimeMillis() < deadline) {
            val r = one()
            counts[r] = (counts[r] ?: 0) + 1
            runs++
            if (r == -100) break
            if (runs - (counts[correct] ?: 0) >= 20) break // enough evidence
        }
        val bad = runs - (counts[correct] ?: 0)
        println("HUNT_THREADS $name: runs=$runs outcomes=$counts correct=$correct other=$bad")
        return bad
    }

    @Test fun threads() {
        val badNatural = stress("natural", 2, 100_000L, 2_000_000) {
            val s = MergeState(TimelineBarrier(2))
            runOnce(s, ParserA(s), ParserB(s))
        }
        val badPreset = stress("preset", 1, 40_000L, 2_000_000) {
            val s = MergeState(BarrierAfterFirstEvents())
            runOnce(s, PresetParserA(s), PresetParserB(s))
        }
        check(badNatural == 0 && badPreset == 0) {
            "B's 1007 passed ahead of an older event of A with real threads: natural $badNatural, preset $badPreset"
        }
    }
}

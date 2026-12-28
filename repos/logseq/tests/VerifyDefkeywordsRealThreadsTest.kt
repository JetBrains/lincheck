// Verifier's check of F1 without Lincheck: two real threads expand `defkeywords` at the same moment, round after round,
// through the same macro function the finding tests call (Logseq.ORIGINAL, the AOT-compiled upstream macro).
//
// Round of phase "missed": registry {:hunt/kw3}; thread 1 expands (defkeywords :hunt/kw1 ...) from undo_redo.cljs,
// thread 2 the same keyword from sync/const.cljs. Sequentially exactly one of them throws; "ok || ok" is the missed
// duplicate of FindingDefkeywordsMissedDuplicateTest.
// Round of phase "lost": registry {:hunt/kw3}; thread 1 defines :hunt/kw1, thread 2 :hunt/kw2; afterwards the registry
// must hold kw1, kw2 and kw3; a missing keyword is the lost update of FindingDefkeywordsLostUpdateTest.
//
// The workers spin on a volatile round number, so both start each round within a few hundred nanoseconds.
// The method fails (status FAIL) when either outcome is seen, and prints the counts.
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test

class VerifyDefkeywordsRealThreadsTest {
    @Test fun stress() {
        val impl = Logseq.ORIGINAL
        val rounds = 50_000
        val report = StringBuilder()
        var failures = 0
        for (phase in listOf("missed", "lost")) {
            val kwOf = if (phase == "missed") intArrayOf(1, 1) else intArrayOf(1, 2)
            val round = AtomicInteger(0)
            val done = AtomicInteger(0)
            val results = arrayOfNulls<String>(2)
            val workers = (0..1).map { i ->
                Thread {
                    for (r in 1..rounds) {
                        while (round.get() < r) Thread.onSpinWait()
                        results[i] = impl.define(i + 1, kwOf[i])
                        done.incrementAndGet()
                    }
                }
            }
            val outcomes = HashMap<String, Int>()
            impl.reset(Logseq.REGISTRY_KW3)
            workers.forEach { it.start() }
            val start = System.nanoTime()
            for (r in 1..rounds) {
                impl.reset(Logseq.REGISTRY_KW3)
                round.set(r)
                while (done.get() < 2 * r) Thread.onSpinWait()
                val outcome = if (phase == "missed") "${results[0]} || ${results[1]}" else "registry=" + impl.registered()
                outcomes.merge(outcome, 1) { a, b -> a + b }
            }
            workers.forEach { it.join() }
            val millis = (System.nanoTime() - start) / 1_000_000
            val bad = if (phase == "missed") outcomes["ok || ok"] ?: 0
                      else outcomes.filterKeys { it != "registry=kw1,kw2,kw3" }.values.sum()
            failures += bad
            report.append("phase=$phase rounds=$rounds millis=$millis outcomes=$outcomes bad=$bad\n")
        }
        println(report)
        check(failures == 0) { "F1 reproduced with real threads:\n$report" }
    }
}

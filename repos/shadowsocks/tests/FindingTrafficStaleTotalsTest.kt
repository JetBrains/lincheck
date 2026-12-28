// shadowsocks-android @ae28fd91 — TrafficMonitor: under the Java memory model, requestUpdate can see the plain flag
// `dirty` set by the listener thread and still read the old totals from `current` (no ordering between the plain
// stores at TrafficMonitor.kt:48-49 and the plain loads at 70-71); it then clears `dirty`, and the report is lost.
// See ShadowsocksSupport.kt for the program.
//
// One report changes tx only (tx 5, rx 0), so the listener sets `dirty` once and no interleaving can lose it.
// Handled atomically, the report gives "0,0,false / 5,0,true" (first poll before it) or "5,0,true / 5,0,true"
// (first poll after it).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val BEFORE = "0,0,false / 5,0,true"
private const val AFTER = "5,0,true / 5,0,true"

private val ALLOWED = setOf(BEFORE, AFTER)

private fun atomic(o: String): Boolean = o == BEFORE || o == AFTER

class FindingTrafficStaleTotalsTest {
    init {
        check(warmUp { pollDuringReport(5, 0, overlap = false) } == AFTER)
    }

    /**
     * The witness search comes first and stops at the first outcome outside the allowed ones, printing its execution
     * graph; then all outcomes of the overlapping program; the control (sequential) runs under SC only.
     */
    private fun checkModel(model: Model) {
        var t = System.nanoTime()
        val witness = show("witness search", explore(model, cap(model), stopOnException = true) {
            val o = pollDuringReport(5, 0, overlap = true)
            check(atomic(o)) { "first poll / second poll = $o" }
            o
        }, t)
        t = System.nanoTime()
        val overlap = show("overlap, all outcomes", explore(model, cap(model)) { pollDuringReport(5, 0, overlap = true) }, t)
        t = System.nanoTime()
        val control = if (model == Model.SC) show("control", explore(model) { pollDuringReport(5, 0, overlap = false) }, t) else null
        verifyExplorations(witness, overlap, ALLOWED, control, AFTER)
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) {
            val o = pollDuringReport(5, 0, overlap = false)
            check(o == AFTER) { "control: $o" }
        }
        Lincheck.runConcurrentTest(10_000) {
            val o = pollDuringReport(5, 0, overlap = true)
            check(atomic(o)) { "first poll / second poll = $o" }
        }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

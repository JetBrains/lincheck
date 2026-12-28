// shadowsocks-android @ae28fd91 — TrafficMonitor: a stat report that changes both totals can be lost for good,
// because requestUpdate copies `current` and then clears `dirty` while the listener thread is between its two updates
// (TrafficMonitor.kt:47-54 against 70-75). See ShadowsocksSupport.kt for the program.
//
// One report (tx 5, rx 7) arrives while the service polls; the service polls again after the report was handled.
// Handled atomically, the report gives "0,0,false / 5,7,true" (first poll before it) or "5,7,true / 5,7,true"
// (first poll after it). Any other outcome shows totals that no report ever carried.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val BEFORE = "0,0,false / 5,7,true"
private const val AFTER = "5,7,true / 5,7,true"

private val ALLOWED = setOf(BEFORE, AFTER)

/** The report is lost for good: the second poll, after the report was handled, still misses rx. */
private const val LOST = "5,0,true / 5,0,true"

/** The first poll shows half the report; the second poll repairs it. */
private const val TORN = "5,0,true / 5,7,true"

class FindingTrafficLostUpdateTest {
    init {
        check(warmUp { pollDuringReport(5, 7, overlap = false) } == AFTER)
    }

    /**
     * The witness search comes first and stops at the first execution that loses the report for good, printing its
     * execution graph; then all outcomes of the overlapping program (SC, or JMM when the witness search passed);
     * the control (sequential) runs under SC only.
     */
    private fun checkModel(model: Model) {
        var t = System.nanoTime()
        val witness = show("witness search", explore(model, cap(model), stopOnException = true) {
            val o = pollDuringReport(5, 7, overlap = true)
            check(o != LOST) { "first poll / second poll = $o" }
            o
        }, t)
        // Every interleaving is an execution of the relaxed model too: once the witness fails under JMM,
        // the full histogram (many more executions than under SC) adds nothing.
        check(model != Model.JMM || witness.exceptions.isEmpty()) { "witness search: an outcome outside $ALLOWED, see above" }
        t = System.nanoTime()
        val overlap = show("overlap, all outcomes", explore(model, cap(model)) { pollDuringReport(5, 7, overlap = true) }, t)
        t = System.nanoTime()
        val control = if (model == Model.SC) show("control", explore(model) { pollDuringReport(5, 7, overlap = false) }, t) else null
        verifyExplorations(witness, overlap, ALLOWED, control, AFTER)
    }

    /** The classic checker stops at the first failing interleaving, so each wrong outcome gets its own search. */
    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) {
            val o = pollDuringReport(5, 7, overlap = false)
            check(o == AFTER) { "control: $o" }
        }
        val found = mutableListOf<String>()
        for (wrong in listOf(LOST, TORN)) {
            try {
                Lincheck.runConcurrentTest(10_000) {
                    val o = pollDuringReport(5, 7, overlap = true)
                    check(o != wrong) { "first poll / second poll = $o" }
                }
                println("outcome '$wrong': not found")
            } catch (e: LincheckAssertionError) {
                println("outcome '$wrong' found:\n$e")
                found += wrong
            }
        }
        check(found.isEmpty()) { "outcomes outside $ALLOWED: $found" }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

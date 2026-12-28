// shadowsocks-android @ae28fd91 — TrafficMonitor: when the service stops, persistStats reads the totals while the
// listener thread may still be storing the last report (ProxyInstance.kt:140-141 does not wait for it), so the profile
// can get half a report: tx counted, rx not (TrafficMonitor.kt:98-99 against 48-52). See ShadowsocksSupport.kt.
//
// The profile had (100, 200); one report (5, 7) is being handled when the service stops. Handled atomically, the
// report is persisted entirely ("105,207") or not at all ("100,200"); a mixed result is half a report.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val NOT_COUNTED = "100,200"
private const val COUNTED = "105,207"

private val ALLOWED = setOf(NOT_COUNTED, COUNTED)

private fun atomic(o: String): Boolean = o == NOT_COUNTED || o == COUNTED

class FindingTrafficPersistTornTest {
    init {
        check(warmUp { persistDuringReport(overlap = false) } == COUNTED)
    }

    /**
     * The witness search comes first and stops at the first outcome outside the allowed ones, printing its execution
     * graph; then all outcomes of the overlapping program (SC, or JMM when the witness search passed);
     * the control (sequential) runs under SC only.
     */
    private fun checkModel(model: Model) {
        var t = System.nanoTime()
        val witness = show("witness search", explore(model, cap(model), stopOnException = true) {
            val o = persistDuringReport(overlap = true)
            check(atomic(o)) { "persisted totals = $o" }
            o
        }, t)
        // Every interleaving is an execution of the relaxed model too: once the witness fails under JMM,
        // the full histogram (many more executions than under SC) adds nothing.
        check(model != Model.JMM || witness.exceptions.isEmpty()) { "witness search: an outcome outside $ALLOWED, see above" }
        t = System.nanoTime()
        val overlap = show("overlap, all outcomes", explore(model, cap(model)) { persistDuringReport(overlap = true) }, t)
        t = System.nanoTime()
        val control = if (model == Model.SC) show("control", explore(model) { persistDuringReport(overlap = false) }, t) else null
        verifyExplorations(witness, overlap, ALLOWED, control, COUNTED)
    }

    /** The classic checker stops at the first failing interleaving, so each wrong outcome gets its own search. */
    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) {
            val o = persistDuringReport(overlap = false)
            check(o == COUNTED) { "control: $o" }
        }
        val found = mutableListOf<String>()
        for (wrong in listOf("105,200", "100,207")) {
            try {
                Lincheck.runConcurrentTest(10_000) {
                    val o = persistDuringReport(overlap = true)
                    check(o != wrong) { "persisted totals = $o" }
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

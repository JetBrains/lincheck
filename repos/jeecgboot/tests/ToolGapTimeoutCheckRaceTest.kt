// Tool gap G2, verifier's first reduction probe (negative result). One thread does plain writes to an IntArray for
// longer than a deliberately short invocation timeout. The invocation times out while the thread is still adding
// events (thread dump in out/verify-logs/ToolGapTimeoutCheckRaceTest.sc.log); after the timeout the strategy resets the
// graph (EventStructure.abortExploration) and runs the full consistency check, WritesBeforeOrder.compute included,
// yet the run ends with a plain "execution has hung" report and no ConcurrentModificationException: a thread that is
// between two events when the reset happens does not race visibly with the check (see VERIFY.md, G2).
// Not a reproducer of G2; kept with its log as the record of what does not trigger it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapTimeoutCheckRaceTest {
    private val cells = IntArray(CELLS)

    // Plain writes only (no shared reads, no CAS), so that the test thread never runs a consistency check itself.
    @Operation
    fun fill(): Int {
        val a = cells
        var i = 0
        while (i < WRITES) {
            a[i and (CELLS - 1)] = i
            i++
        }
        return 0
    }

    private fun options() = LincheckSettings {
        // The operation takes longer than this under sc/jmm, so the invocation times out while the thread runs on.
        invocationTimeoutMs = 1_000
        modelChecking {
            // A long loop that runs alone is not a livelock; keep loopBound * 100 below Int.MAX_VALUE.
            loopDetection { loopBound = 10_000_000; loopIterationsBeforeThreadSwitch = 10_000_000 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTimeoutCheckRaceTest::fill) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // 4096 locations keep each location's writes-before matrix small (WritesBeforeOrder allocates writes^2 bytes
        // per location); 600_000 writes keep the thread busy well past the timeout without exhausting the heap.
        const val CELLS = 4096
        const val WRITES = 600_000
    }
}

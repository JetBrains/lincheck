// Tool gap G2, verifier's second reduction probe (negative result, no library code). Suspected mechanism: after an
// invocation timeout the experimental checker resets the graph (EventStructure.abortExploration) and runs the full
// consistency check (EventStructureStrategy.runNextExploration, line 181) while the timed-out test thread still adds
// events to that same graph; an added event calls WritesBeforeOrder.onAdd -> invalidate -> relations.clear()
// (WritesBeforeOrder.kt:63-65, 89-93) while the checker iterates `relations` in WritesBeforeOrder.compute (line 99).
// Here the execution that times out is the second one: thread 1 reads the initial x = 0 although thread 0's write
// x = 1 came first, then runs plain writes past the deliberately short invocation timeout.
//
// Result (out/verify-logs/ToolGapTimeoutCheckCmeTest.sc.log): the thread is still adding events at the timeout, but
// the run ends with a plain "execution has hung" report and no crash, like the one-thread probe
// (ToolGapTimeoutCheckRaceTest). The original crash most likely needs the thread inside one long event addition (a
// lock acquisition's canAppendLockResponse full check) when the reset happens; see VERIFY.md, G2.
// Not a reproducer of G2; kept with its log as the record of what does not trigger it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapTimeoutCheckCmeTest {
    private var x: Int = 0
    private val cells = IntArray(CELLS)

    @Operation
    fun write() {
        x = 1
    }

    // First execution: thread 0 runs first and to completion (the experimental strategy does not preempt), so this
    // read sees 1 and returns at once. Second execution: the read sees the initial 0, and the long loop runs.
    @Operation
    fun readThenFill(): Int {
        if (x != 0) return 1
        val a = cells
        var i = 0
        while (i < WRITES) {
            a[i and (CELLS - 1)] = i
            i++
        }
        return 0
    }

    private fun options() = LincheckSettings {
        invocationTimeoutMs = 1_000
        modelChecking {
            loopDetection { loopBound = 10_000_000; loopIterationsBeforeThreadSwitch = 10_000_000 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTimeoutCheckCmeTest::write) }
                    thread { actor(ToolGapTimeoutCheckCmeTest::readThenFill) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // 4096 locations keep each location's writes-before matrix small (writes^2 bytes per location);
        // 600_000 writes keep the thread busy past the timeout without exhausting the heap.
        const val CELLS = 4096
        const val WRITES = 600_000
    }
}

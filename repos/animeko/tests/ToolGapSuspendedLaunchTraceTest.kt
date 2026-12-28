// Lincheck report defect (verifier of animeko, G2): a coroutine that an actor launches and that stays suspended
// makes the classic report drop every other thread from the interleaving.
//
// When a suspend call returns COROUTINE_SUSPENDED, traceToTree keeps its call node open, expecting the actor's own
// coroutine to resume in the same thread (lincheck_trace/TraceNodes.kt:278-284). A coroutine started from a plain
// actor with launch(UNDISPATCHED) that suspends is never resumed there, so the open nodes stay: every later event of
// that thread, the later actors and the PARALLEL/POST section delimiters included, becomes their child.
// splitIntoSections (lincheck_trace/TraceReporter.kt:93-150) looks for delimiters only among the top-level nodes of
// the first thread, finds the INIT one alone, and builds that section with empty columns for all other threads.
//
// Two classes with the same racy counter (inc() || inc() loses an update, so both fail) and an init actor that
// launches a coroutine: in G2SuspendedInit it suspends for good, in G2CompletingInit it completes.
// Expected: the interleaving shows thread 2's inc() in both reports. Observed (G2): not in the first one.
// The test PASSES when G2 reproduces (thread 2 absent with the suspended launch, present without it).
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class G2NoOpDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {}
}

suspend fun g2SuspendForever(): Unit = suspendCancellableCoroutine { }

class G2SuspendedInit {
    private val scope = CoroutineScope(G2NoOpDispatcher())
    private var x = 0

    @Operation fun launchCoroutine() { scope.launch(start = CoroutineStart.UNDISPATCHED) { g2SuspendForever() } }
    @Operation fun inc(): Int { val v = x; x = v + 1; return v }
    @Operation fun get(): Int = x
}

class G2CompletingInit {
    private val scope = CoroutineScope(G2NoOpDispatcher())
    private var x = 0

    @Operation fun launchCoroutine() { scope.launch(start = CoroutineStart.UNDISPATCHED) { } }
    @Operation fun inc(): Int { val v = x; x = v + 1; return v }
    @Operation fun get(): Int = x
}

class ToolGapSuspendedLaunchTraceTest {
    private fun suspendedOptions() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(G2SuspendedInit::launchCoroutine) }
                parallel {
                    thread { actor(G2SuspendedInit::inc) }
                    thread { actor(G2SuspendedInit::inc) }
                }
                post { actor(G2SuspendedInit::get) }
            }
        }
    }

    private fun completingOptions() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(G2CompletingInit::launchCoroutine) }
                parallel {
                    thread { actor(G2CompletingInit::inc) }
                    thread { actor(G2CompletingInit::inc) }
                }
                post { actor(G2CompletingInit::get) }
            }
        }
    }

    private fun report(run: () -> Unit): String =
        try { run(); "NO FAILURE" } catch (e: Throwable) { e.message ?: e.toString() }

    /** Lines of the interleaving table whose second column holds an event. */
    private fun thread2Lines(report: String): Int {
        val start = report.indexOf("The following interleaving leads to the error:")
        if (start < 0) return -1
        val end = report.indexOf("Detailed trace:", start).takeIf { it > 0 } ?: report.length
        return report.substring(start, end).lines().count { line ->
            val cols = line.split("|")
            cols.size >= 4 && cols[2].isNotBlank() && "Thread 2" !in cols[2]
        }
    }

    @Test
    fun classic() {
        val suspended = report { Lincheck.runConcurrentTest(suspendedOptions(), G2SuspendedInit::class.java) }
        val completing = report { Lincheck.runConcurrentTest(completingOptions(), G2CompletingInit::class.java) }
        println("===== G2SuspendedInit (init actor launches a coroutine that stays suspended)\n$suspended")
        println("===== G2CompletingInit (init actor launches a coroutine that completes)\n$completing")
        val s = thread2Lines(suspended)
        val c = thread2Lines(completing)
        println("VERIFY_RESULT G2 thread2LinesInInterleaving suspended=$s completing=$c")
        check(s == 0 && c > 0) { "G2 not reproduced: thread-2 lines suspended=$s completing=$c" }
    }
}

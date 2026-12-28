// ReVanced Manager @2a88257b — the lost action of FindingStoreLostActionTest with the app's real scheduling: no Lincheck,
// the store on CoroutineScope(Dispatchers.Default) as in SourceManager.kt:85-88, the runner's 200 ms timeout on
// kotlinx.coroutines' real DefaultExecutor thread.
//
// One round: dispatch("a") and wait until the runner has executed it (it then waits in withTimeoutOrNull(200L) {
// receive() }, Redux.kt:41); from 196 ms on, keep every worker of Dispatchers.Default busy for about 16 ms (tasks that
// sleep, no CPU); dispatch("b") at 198.0 + k * 0.2 ms (k = 0..19); after 300 ms check whether "b" ran. The busy
// workers are a stress condition: they only widen the window between the hand-over of "b" to the waiting receive()
// and the moment a worker runs the resumed runner; on an idle pool that window is the pickup latency of
// Dispatchers.Default. The same rounds on the test-only FixedStore are the control.
import app.revanced.manager.data.redux.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test

class StoreRealDispatcherDemoTest {
    private val busyTasks = 2 * Runtime.getRuntime().availableProcessors()

    private fun awaitNanos(deadline: Long) {
        while (System.nanoTime() < deadline) Thread.onSpinWait()
    }

    /** Returns whether dispatch("b") was executed. */
    private fun round(fixed: Boolean, offsetMicros: Long): Boolean {
        val scope = CoroutineScope(Dispatchers.Default)
        val dispatch: suspend (String) -> Unit
        val state: () -> String
        if (fixed) {
            val s = FixedStore(scope, "")
            dispatch = { s.dispatch(Append(it)) }
            state = { s.state.value }
        } else {
            val s = Store(scope, "")
            dispatch = { s.dispatch(Append(it)) }
            state = { s.state.value }
        }
        runBlocking { dispatch("a") }
        while (state() != "a") Thread.onSpinWait()
        val idle = System.nanoTime() // the runner is about to wait in receive() with its 200 ms timeout
        Thread.sleep(190)
        awaitNanos(idle + 196_000_000)
        repeat(busyTasks) { scope.launch { Thread.sleep(8) } }
        awaitNanos(idle + 198_000_000 + offsetMicros * 1000)
        runBlocking { dispatch("b") }
        Thread.sleep(300)
        val executed = state() == "ab"
        scope.cancel()
        return executed
    }

    @Test fun realThreads() {
        val n = 40
        val lost = IntArray(2)
        for ((i, fixed) in listOf(false, true).withIndex()) {
            val lostOffsets = mutableListOf<Long>()
            for (k in 0 until n) {
                val offset = (k % 20) * 200L
                if (!round(fixed, offset)) {
                    lost[i]++
                    lostOffsets += offset
                }
            }
            println(
                "HUNT_DEMO ${if (fixed) "FixedStore" else "Store"}: ${lost[i]} of $n dispatches of \"b\" never executed; " +
                    "send offsets after 198 ms (µs) of the lost ones: $lostOffsets"
            )
        }
        check(lost[0] == 0 && lost[1] == 0) { "lost actions: Store ${lost[0]} of $n, FixedStore ${lost[1]} of $n" }
    }
}

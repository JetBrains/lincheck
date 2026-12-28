// Verifier's check of F1 on the app's real scheduling, without Lincheck and without tight timing: the store on
// CoroutineScope(Dispatchers.Default) as in SourceManager.kt:85-88, its 200 ms idle timeout on the real
// kotlinx.coroutines DefaultExecutor thread (Dispatchers.Default is not a Delay, Delay.kt:149, DefaultExecutor.kt:10-22).
//
// One round: dispatch("a"), wait until the runner has executed it and waits in withTimeoutOrNull(200L) { receive() }
// (Redux.kt:41). Block every worker of Dispatchers.Default on a latch, dispatch("b") from the test thread (send hands
// "b" to the waiting receive and queues the resumed runner), wait until the 200 ms deadline has passed on the
// DefaultExecutor thread, release the workers. Then dispatch("c") to show that the store works again and "b" is gone
// for good. Store: expected "ac" (b lost); the test-only FixedStore (select with onTimeout) is the control: "abc".
import app.revanced.manager.data.redux.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VerifyStoreBlockedPoolTest {
    // Dispatchers.Default runs CPU tasks on exactly this many workers (kotlinx.coroutines CORE_POOL_SIZE).
    private val workers = maxOf(2, Runtime.getRuntime().availableProcessors())

    private fun round(fixed: Boolean): String {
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
        val idle = System.nanoTime() // the runner now registers its 200 ms timeout and suspends in receive()
        Thread.sleep(20)
        val started = CountDownLatch(workers)
        val release = CountDownLatch(1)
        val blockers = CoroutineScope(Dispatchers.Default)
        repeat(workers) { blockers.launch { started.countDown(); release.await() } }
        check(started.await(5, TimeUnit.SECONDS)) { "not every worker of Dispatchers.Default got blocked" }
        val sentAt = (System.nanoTime() - idle) / 1_000_000
        runBlocking { dispatch("b") }
        while (System.nanoTime() - idle < 300_000_000) Thread.sleep(5) // the deadline passes on DefaultExecutor
        release.countDown()
        Thread.sleep(150)
        val afterB = state()
        runBlocking { dispatch("c") }
        Thread.sleep(150)
        val afterC = state()
        scope.cancel()
        blockers.cancel()
        return "b sent at ${sentAt} ms: after b=$afterB after c=$afterC"
    }

    @Test fun realThreads() {
        println("HUNT_INFO Dispatchers.Default CPU workers blocked per round: $workers")
        val rounds = 10
        val lost = IntArray(2)
        for ((i, fixed) in listOf(false, true).withIndex()) {
            val name = if (fixed) "FixedStore" else "Store"
            repeat(rounds) { k ->
                val r = round(fixed)
                if (!r.endsWith("after b=ab after c=abc")) lost[i]++
                println("HUNT_VERIFY $name round $k: $r")
            }
            println("HUNT_VERIFY $name: ${lost[i]} of $rounds dispatches of \"b\" never executed")
        }
        check(lost[0] == 0 && lost[1] == 0) { "lost actions: Store ${lost[0]} of $rounds, FixedStore ${lost[1]} of $rounds" }
    }
}

// ReVanced Manager @2a88257b — Store.dispatch() returns, but its action never runs:
// the runner's 200 ms idle timeout (Redux.kt:41) fires after the dispatched action was handed to its receive().
//
// The threads of the app:
//  - initial: dispatch("a"), and the worker runs the runner, which executes "a" and then waits in
//    withTimeoutOrNull(200L) { queueChannel.receive() } (Redux.kt:41);
//  - app thread: dispatch("b") (Redux.kt:27-36);
//  - timer thread (DefaultExecutor): the 200 ms deadline of that wait passes (TimeoutCoroutine.run, Timeout.kt:156-158);
//  - worker thread (Dispatchers.Default): runs the coroutines dispatched to it;
//  - after: the worker runs whatever is still queued.
// Expected: the state is "ab" (every dispatched action is executed). Bug: the state stays "a".
// `sent` says whether dispatch("b") has returned. `waiting` is the number of registered timeouts at the end: 1 while
// the runner waits for the next action, 0 once it has stopped (also correct when "b" ran and the timer then ended the
// runner's next idle wait).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

fun lostAction(make: (ManualDispatcher) -> StoreUnderTest): String {
    val d = ManualDispatcher()
    val store = make(d)
    store.dispatchNow("a")
    d.runTasks()
    val sent = AtomicReference<AtomicBoolean>()
    val app = thread { sent.set(store.dispatch("b")) }
    val clock = thread { d.fireTimers() }
    val worker = thread { d.runTasks() }
    app.join()
    clock.join()
    worker.join()
    d.runTasks()
    return "state=${store.state()} sent=${sent.get().get()} waiting=${d.pendingTimers()}"
}

/** One fixed order of the same steps, on one thread: the app's dispatch, then the timer, then the worker. */
fun lostActionInOrder(make: (ManualDispatcher) -> StoreUnderTest): String {
    val d = ManualDispatcher()
    val store = make(d)
    store.dispatchNow("a")
    d.runTasks()
    val sent = store.dispatch("b")
    d.fireTimers()
    d.runTasks()
    return "state=${store.state()} sent=${sent.get()} waiting=${d.pendingTimers()}"
}

/** Throws on a lost action, so that the checkers stop at the failing execution and print it. */
fun checkedLostAction(make: (ManualDispatcher) -> StoreUnderTest): String {
    val r = lostAction(make)
    check(r.startsWith("state=ab sent=true")) { "dispatched action lost: $r (expected state=ab sent=true)" }
    return r
}

fun originalLostAction(): String = checkedLostAction(::OriginalStore)

class FindingStoreLostActionTest {
    private fun warmUp() {
        printCoroutinesJar()
        println("HUNT_INFO real threads: ${lostAction(::OriginalStore)}")
        println("HUNT_INFO fixed order dispatch, timer, worker on one thread: ${lostActionInOrder(::OriginalStore)}")
    }

    private fun experimental(model: Model) {
        warmUp()
        val e = explore(model, invocations = 5000, stopOnException = true, block = ::originalLostAction)
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "a dispatched action was lost, see the report above" }
    }

    @Test fun classic() {
        warmUp()
        Lincheck.runConcurrentTest(3000) { originalLostAction() }
    }

    @Test fun sc() = experimental(Model.SC)
    @Test fun jmm() = experimental(Model.JMM)
}

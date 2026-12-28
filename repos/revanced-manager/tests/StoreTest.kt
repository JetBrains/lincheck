// ReVanced Manager @2a88257b — app.revanced.manager.data.redux.Store (Redux.kt): the runner start/stop protocol.
//
// The Store promises that actions run one at a time, in dispatch order, on a single runner coroutine that it starts on
// demand and stops after 200 ms without actions (Redux.kt:22-36, 39-49; "Do not touch these without the lock").
// These litmus programs check that protocol without the timeout race of FindingStoreLostActionTest (no timer fires
// while an action is in flight): every dispatched action runs exactly once, at most one runner is started
// (`waiting` counts the registered idle timeouts at the end, one per waiting runner), and dispatch() returns.
// Threads: "app" calls dispatch, "worker" runs the coroutines dispatched to the store's scope (Dispatchers.Default in
// the app), the timer thread is the main thread of the program, firing the idle timeout before the parallel part.
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private fun outcome(store: StoreUnderTest, vararg sent: AtomicReference<AtomicBoolean>): String {
    var allSent = true
    for (s in sent) if (!s.get().get()) allSent = false
    return "state=${store.state()} sent=$allSent waiting=${store.d.pendingTimers()}"
}

private fun expect(r: String, vararg allowed: String): String {
    for (a in allowed) if (r == a) return r
    throw IllegalStateException("unexpected outcome $r")
}

/** P1: two dispatches into a store without a runner: exactly one runner is started. */
fun storeTwoDispatchers(): String {
    val store = OriginalStore(ManualDispatcher())
    val a = AtomicReference<AtomicBoolean>()
    val b = AtomicReference<AtomicBoolean>()
    val t1 = thread { a.set(store.dispatch("a")) }
    val t2 = thread { b.set(store.dispatch("b")) }
    t1.join()
    t2.join()
    val launched = store.d.dispatched.get()
    store.d.runTasks()
    return expect(
        "launched=$launched " + outcome(store, a, b),
        "launched=1 state=ab sent=true waiting=1", "launched=1 state=ba sent=true waiting=1",
    )
}

/** P2: the runner, after its idle timeout, decides whether to stop while the app dispatches. */
fun storeDispatchWhileRunnerStops(): String {
    val store = OriginalStore(ManualDispatcher())
    store.dispatchNow("a")
    store.d.runTasks()
    store.d.fireTimers()
    val b = AtomicReference<AtomicBoolean>()
    val worker = thread { store.d.runTasks() }
    val app = thread { b.set(store.dispatch("b")) }
    worker.join()
    app.join()
    store.d.runTasks()
    return expect(outcome(store, b), "state=ab sent=true waiting=1")
}

/** P3: two dispatches hand their actions to the waiting runner. */
fun storeTwoSendersToWaitingRunner(): String {
    val store = OriginalStore(ManualDispatcher())
    store.dispatchNow("a")
    store.d.runTasks()
    val b = AtomicReference<AtomicBoolean>()
    val c = AtomicReference<AtomicBoolean>()
    val t1 = thread { b.set(store.dispatch("b")) }
    val t2 = thread { c.set(store.dispatch("c")) }
    t1.join()
    t2.join()
    store.d.runTasks()
    return expect(outcome(store, b, c), "state=abc sent=true waiting=1", "state=acb sent=true waiting=1")
}

/** P4: the app dispatches while the worker starts the runner and executes the first action. */
fun storeDispatchWhileRunnerBusy(): String {
    val store = OriginalStore(ManualDispatcher())
    store.dispatchNow("a")
    val b = AtomicReference<AtomicBoolean>()
    val worker = thread { store.d.runTasks() }
    val app = thread { b.set(store.dispatch("b")) }
    worker.join()
    app.join()
    store.d.runTasks()
    return expect(outcome(store, b), "state=ab sent=true waiting=1")
}

class StoreTest {
    private val programs = arrayOf(
        "P1 two dispatchers" to ::storeTwoDispatchers,
        "P2 dispatch while the runner stops" to ::storeDispatchWhileRunnerStops,
        "P3 two senders to the waiting runner" to ::storeTwoSendersToWaitingRunner,
        "P4 dispatch while the runner is busy" to ::storeDispatchWhileRunnerBusy,
    )

    // 200 interleavings per program: the first run with 1000 needed 83 s for P1 alone (out/logs/StoreTest.classic.run1.log).
    @Test fun classic() {
        printCoroutinesJar()
        classicAll(200, *programs)
    }

    @Test fun sc() {
        printCoroutinesJar()
        exploreAll(Model.SC, 1000, *programs)
    }

    @Test fun jmm() {
        printCoroutinesJar()
        exploreAll(Model.JMM, 1000, *programs)
    }
}

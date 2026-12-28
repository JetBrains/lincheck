// Lottie 6.7.1 — com.airbnb.lottie.LottieTask: a listener that the main thread adds while the task completes on the
// executor's worker thread is called twice.
//
// setResult (LottieTask.java:81-87) runs on the worker: it stores the result in the volatile field `result` (line 85)
// and posts notifyListenersInternal to the main thread (line 152). addListener (lines 94-102) calls the new listener
// at once when `result` is already set (lines 95-98) and then adds it to the listener set (line 100). When the main
// thread adds its listener after line 85 but before it runs the posted message, the listener is called by addListener
// and again by the posted notifySuccessListeners (lines 169-176), which copies the set that now contains it.
// Contract: "If the task has completed, the listener will be called synchronously" (line 90) and "A task will produce
// a single result or a single failure" (line 27); upstream treated this double call as a bug (issue #2449) and fixed
// only the case where the result is set on the main thread (PR #2470, the branch at line 149).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The main thread adds a listener while the worker completes the task; once the worker is done, the main thread runs
 * the posted messages. Returns how often the listener was called (1 is expected).
 *
 * @param addBeforeStart control: the listener is added before the worker starts; then 1 is the only outcome.
 */
fun mainThreadListener(addBeforeStart: Boolean): Int {
    val main = becomeMainThread()
    val pending = PendingTask(fail = false)
    val calls = AtomicInteger()
    val worker = pending.worker()
    if (addBeforeStart) addCountingListener(pending.task, false, calls)
    worker.start()
    if (!addBeforeStart) addCountingListener(pending.task, false, calls)
    worker.join()
    main.runPendingForTest()
    return calls.get()
}

class FindingLottieTaskDoubleNotificationTest {
    init {
        initLottieTask()
        check(mainThreadListener(addBeforeStart = true) == 1)
    }

    private fun checkModel(model: Model) {
        val control = explore(model, invocations = 20_000) { mainThreadListener(addBeforeStart = true) }
        println("control (listener added before the worker starts): $control")
        val e = explore(model, invocations = 20_000) { mainThreadListener(addBeforeStart = false) }
        println("listener added while the worker completes: $e")
        check(control.exhausted && control.failure == null && control.exceptions.isEmpty() &&
            control.distinctValues == setOf(1)) { "control: unexpected result, see above" }
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(e.distinctValues == setOf(1)) { "the listener was called ${e.distinctValues - 1} times" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) {
            val n = mainThreadListener(addBeforeStart = true)
            check(n == 1) { "control: the listener was called $n times" }
        }
        Lincheck.runConcurrentTest(10_000) {
            val n = mainThreadListener(addBeforeStart = false)
            check(n == 1) { "the listener was called $n times" }
        }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

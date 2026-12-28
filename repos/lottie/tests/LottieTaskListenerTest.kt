// Lottie 6.7.1 — com.airbnb.lottie.LottieTask: is every listener told the result exactly once?
//
// Three threads: the executor's worker completes the task, the main thread adds listener A, and a background thread
// adds listener B (LottieCompositionFactory.fromUrl and the other factory methods may be called from any thread, and
// LottieTask's add/remove methods are synchronized). Once all three are done, the main thread runs the messages that
// were posted to it, as Android's main loop does. The task promises "If the task has completed, the listener will be
// called synchronously" (LottieTask.java:90) and "A task will produce a single result or a single failure" (line 27),
// so each listener must be called exactly once: neither lost (an add racing with the notification) nor repeated.
// The outcome is encoded as 10 * (calls of A) + (calls of B): 11 is the only correct value.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Returns 10 * (calls of the main thread's listener) + (calls of the background thread's listener). */
fun threeThreads(fail: Boolean): Int {
    val main = becomeMainThread()
    val pending = PendingTask(fail)
    val a = AtomicInteger()
    val b = AtomicInteger()
    val worker = pending.worker()
    val adder = Thread { addCountingListener(pending.task, fail, b) }
    worker.start()
    adder.start()
    addCountingListener(pending.task, fail, a)
    worker.join()
    adder.join()
    main.runPendingForTest()
    return 10 * a.get() + b.get()
}

/** Warm-up and sanity check outside the checkers: both listeners added before the worker starts. */
private fun listenersFirst(fail: Boolean): Int {
    val main = becomeMainThread()
    val pending = PendingTask(fail)
    val a = AtomicInteger()
    val b = AtomicInteger()
    addCountingListener(pending.task, fail, a)
    val adder = Thread { addCountingListener(pending.task, fail, b) }
    adder.start(); adder.join()
    val worker = pending.worker()
    worker.start(); worker.join()
    main.runPendingForTest()
    return 10 * a.get() + b.get()
}

private const val EXACTLY_ONCE = 11

class LottieTaskListenerTest {
    init {
        initLottieTask()
        check(listenersFirst(false) == EXACTLY_ONCE && listenersFirst(true) == EXACTLY_ONCE)
    }

    private fun checkModel(model: Model) {
        val success = explore(model, invocations = 20_000) { threeThreads(fail = false) }
        println("success listeners (10 * main + background): $success")
        val failure = explore(model, invocations = 20_000) { threeThreads(fail = true) }
        println("failure listeners (10 * main + background): $failure")
        for ((name, e) in listOf("success" to success, "failure" to failure)) {
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: checker failure or exception, see above" }
            check(e.distinctValues == setOf(EXACTLY_ONCE)) { "$name: listener call counts ${e.distinctValues}" }
        }
    }

    @Test fun classic() {
        val wrong = mutableListOf<String>()
        for (fail in listOf(false, true)) {
            val name = if (fail) "failure" else "success"
            try {
                Lincheck.runConcurrentTest(5_000) {
                    val o = threeThreads(fail)
                    check(o == EXACTLY_ONCE) { "$name listeners: 10 * main + background = $o" }
                }
                println("$name listeners: always called exactly once in 5000 invocations")
            } catch (e: LincheckAssertionError) {
                println("$name listeners: wrong count found:\n$e")
                wrong += name
            }
        }
        check(wrong.isEmpty()) { "listeners not called exactly once: $wrong" }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

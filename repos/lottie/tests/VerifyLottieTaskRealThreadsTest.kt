// Verifier's check of F1 without Lincheck: the failing order forced with real threads and joins.
//
// The worker completes the task first (start + join): setResult (LottieTask.java:81-87) has stored the result and,
// not being on the main looper (line 149), posted notifyListenersInternal (line 152). Then a listener is added, on the
// main thread or on a background thread, and only then does the main loop run the posted message. Controls: the
// listener added before the worker starts, and the listener added after the main loop ran the posted message.
// Uses the agent's helpers (LottieTaskSupport.kt) and the fake main Looper/Handler (java-src/android/os).
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VerifyLottieTaskRealThreadsTest {
    init {
        initLottieTask()
    }

    private enum class When { BEFORE_START, AFTER_RESULT_BEFORE_LOOP, AFTER_LOOP }

    /** Returns how often the listener was called. */
    private fun run(fail: Boolean, fromBackground: Boolean, at: When): Int {
        val main = becomeMainThread()
        val pending = PendingTask(fail)
        val calls = AtomicInteger()
        val add = {
            if (fromBackground) {
                val t = Thread { addCountingListener(pending.task, fail, calls) }
                t.start(); t.join()
            } else {
                addCountingListener(pending.task, fail, calls)
            }
        }
        if (at == When.BEFORE_START) add()
        val worker = pending.worker()
        worker.start(); worker.join()
        check(pending.task.result != null) { "the worker did not set the result" }
        if (at == When.AFTER_RESULT_BEFORE_LOOP) add()
        val ran = main.runPendingForTest()
        check(ran == 1) { "expected exactly one posted message, got $ran" }
        if (at == When.AFTER_LOOP) add()
        return calls.get()
    }

    @Test fun realThreads() {
        val wrong = ArrayList<String>()
        for (fail in listOf(false, true)) for (bg in listOf(false, true)) for (at in When.values()) {
            val n = run(fail, bg, at)
            val name = "${if (fail) "failure" else "success"} listener, added on the " +
                "${if (bg) "background" else "main"} thread, $at"
            println("$name: called $n time(s)")
            if (n != 1) wrong += "$name: $n"
        }
        check(wrong.isEmpty()) { "listener not called exactly once: $wrong" }
    }
}

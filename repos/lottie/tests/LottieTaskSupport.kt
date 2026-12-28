// Lottie 6.7.1 — helpers shared by the LottieTask tests.
//
// LottieTask (com.airbnb.lottie, LottieTask.java in sources/) runs its callable on LottieTask.EXECUTOR (line 77) and
// notifies its listeners on the Android main thread: setResult (lines 81-87) calls notifyListeners, which runs the
// listeners at once on the main thread and otherwise posts them to a Handler of the main Looper (lines 147-154).
// The tests replace the two collaborators by fakes they control (java-src/android/os, see RESULT.md):
//   * LottieTask.EXECUTOR, a public static field documented as replaceable ("You may change this to run synchronously
//     for testing", lines 33-41), by an executor that keeps the runnable, so the test runs the executor's work on a
//     thread of its own and can join it;
//   * the main Looper and Handler by a FIFO message queue that only the test's main thread drains, as Android's
//     main loop does.
import android.os.Looper
import com.airbnb.lottie.LottieListener
import com.airbnb.lottie.LottieResult
import com.airbnb.lottie.LottieTask
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** Loads LottieTask once, outside the checkers, with its synchronous test executor (no thread pool is created). */
fun initLottieTask() {
    System.setProperty("lottie.testing.directExecutor", "true")
    check(LottieTask.EXECUTOR != null)
}

/**
 * A task as LottieCompositionFactory creates it, `new LottieTask<>(callable)` (LottieTask.java:58-59 and 77).
 * The callable returns a result or, like LottieCompositionFactory's parsers, a `LottieResult` holding the exception.
 */
class PendingTask(fail: Boolean) {
    private val work = arrayOfNulls<Runnable>(1)
    val task: LottieTask<String>

    init {
        LottieTask.EXECUTOR = Executor { work[0] = it }
        task = LottieTask<String>(Callable<LottieResult<String>> {
            if (fail) LottieResult<String>(IllegalStateException("parse failed")) else LottieResult<String>("composition")
        })
    }

    /** The executor's worker thread: runs the callable, then LottieFutureTask.done() calls setResult (line 210 or 212). */
    fun worker(): Thread = Thread { work[0]!!.run() }
}

/** Adds a listener that counts its calls: a success listener, or a failure listener when [fail] is set. */
fun addCountingListener(task: LottieTask<String>, fail: Boolean, calls: AtomicInteger) {
    if (fail) {
        task.addFailureListener(LottieListener<Throwable> { calls.incrementAndGet() })
    } else {
        task.addListener(LottieListener<String> { calls.incrementAndGet() })
    }
}

/** Makes the calling thread the main thread, with an empty message queue. */
fun becomeMainThread(): Looper = Looper.prepareMainLooperForTest()

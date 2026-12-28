// animeko @ 6e12644 — shared fixture of the AtomicSingleTaskExecutor tests
// (me.him188.ani.utils.coroutines.AtomicSingleTaskExecutor, utils/coroutines/src/commonMain/kotlin/SingleTaskExecutor.kt).
//
// Two callers of one executor, as in EpisodeViewModel.savePlayerVolume (EpisodeViewModel.kt:1289-1296: every call
// launches a coroutine that runs `tasker.invoke { delay(200); save }`, so a newer call cancels the older one).
// The callers' coroutines run on a dispatcher the test drives by hand (ManualDispatcher): dispatch() queues the task,
// drain() runs the queue on the calling thread. It stands for the multi-threaded Dispatchers.Default of the view
// models' backgroundScope (AbstractViewModel.kt:34). The executor takes the caller's dispatcher (SingleTaskExecutor.kt:
// 73-76), so the blocks and the callers' resumptions all go through the queue. invoke itself runs on the calling
// thread (CoroutineStart.UNDISPATCHED) up to its first suspension.
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import me.him188.ani.utils.coroutines.SingleTaskExecutor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

class ManualDispatcher : CoroutineDispatcher() {
    private val tasks = java.util.ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(tasks) { tasks.addLast(block) }
    }

    fun drain() {
        while (true) {
            val task = synchronized(tasks) { tasks.pollFirst() } ?: return
            task.run()
        }
    }
}

class ExecutorFixture {
    private val dispatcher = ManualDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private val executor = SingleTaskExecutor()

    @Volatile private var gate: CancellableContinuation<Int>? = null
    @Volatile private var a = "-"
    @Volatile private var b = "-"

    private fun call(block: suspend CoroutineScope.() -> Int, record: (String) -> Unit) {
        val executor = executor
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val r = try {
                "ok" + executor.invoke(block = block)
            } catch (e: CancellationException) {
                "cancelled"
            }
            record(r)
        }
    }

    /** Invocation A; its block waits at [gate] until [finishA]. Returns with A running. */
    fun startA() {
        call({ suspendCancellableCoroutine { gate = it } }) { a = it }
        dispatcher.drain()
    }

    /** A's block returns 1; the dispatcher runs what that schedules. */
    fun finishA() {
        gate!!.resume(1)
        dispatcher.drain()
    }

    /** Invocation B, whose block returns 2 at once. */
    fun invokeB() {
        call({ 2 }) { b = it }
    }

    /** The dispatcher thread runs what is queued. */
    fun drain() = dispatcher.drain()

    fun outcome(): String {
        dispatcher.drain()
        return "A=$a B=$b"
    }

    companion object {
        /** Loads and initialises the classes once, outside the model checker. */
        fun warmUp() {
            ExecutorFixture().run { startA(); invokeB(); drain(); check(outcome() == "A=cancelled B=ok2") { outcome() } }
            ExecutorFixture().run { startA(); finishA(); invokeB(); check(outcome() == "A=ok1 B=ok2") { outcome() } }
            ExecutorFixture().run { startA(); invokeB(); finishA(); check(outcome() == "A=cancelled B=ok2") { outcome() } }
        }
    }
}

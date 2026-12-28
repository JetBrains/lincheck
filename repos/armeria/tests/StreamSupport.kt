// Helpers for the DefaultStreamMessage tests: a test-driven event loop and a recording subscriber.
// Both are created inside every Lincheck invocation (no singletons such as ImmediateEventExecutor.INSTANCE).
import io.netty.util.concurrent.AbstractEventExecutor
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.TimeUnit

/** The cause passed to `tryClose(cause)`: a fresh object without a stack trace. */
class CloseCause : RuntimeException("closed by the writer", null, false, false)

/**
 * A single-threaded "event loop" driven by the test: `execute` queues a task, `runAll` runs the queued tasks
 * (and the tasks they queue) in the calling thread. `inEventLoop()` is true only inside `runAll`, so code
 * running elsewhere hands its work to the loop, as on a real Netty event loop.
 */
class ManualEventLoop : AbstractEventExecutor() {
    private val tasks = java.util.ArrayDeque<Runnable>() // guarded by `this`
    @Volatile private var loopThread: Thread? = null

    override fun inEventLoop(): Boolean = inEventLoop(Thread.currentThread())
    override fun inEventLoop(thread: Thread): Boolean = thread === loopThread

    override fun execute(command: Runnable) {
        synchronized(this) { tasks.addLast(command) }
    }

    fun runAll() {
        loopThread = Thread.currentThread()
        try {
            while (true) {
                val task = synchronized(this) { tasks.pollFirst() } ?: break
                task.run()
            }
        } finally {
            loopThread = null
        }
    }

    override fun isShuttingDown(): Boolean = false
    override fun shutdownGracefully(quietPeriod: Long, timeout: Long, unit: TimeUnit): io.netty.util.concurrent.Future<*> =
        throw UnsupportedOperationException()
    override fun terminationFuture(): io.netty.util.concurrent.Future<*> = throw UnsupportedOperationException()
    @Deprecated("Netty API") override fun shutdown() {}
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = false
}

/** Requests everything on subscription and records the signals it receives, in order. */
class RecordingSubscriber : Subscriber<Int> {
    val events = ArrayList<String>()

    override fun onSubscribe(s: Subscription) {
        s.request(Long.MAX_VALUE)
    }

    override fun onNext(t: Int) {
        events.add(t.toString())
    }

    override fun onError(t: Throwable) {
        events.add(if (t is CloseCause) "closed" else "error")
    }

    override fun onComplete() {
        events.add("complete")
    }
}

// grpc-core 1.85.1 — io.grpc.internal.MaxConnectionIdleManager, driven by two threads the way
// io.grpc.okhttp.OkHttpServerTransport (grpc-okhttp 1.85.1) drives it:
//  - the idle timer task runs on the shared "grpc-timer" ScheduledExecutorService and takes no lock
//    (OkHttpServerTransport.java:254, `maxConnectionIdleManager.start(this::shutdown, scheduledExecutorService)`);
//  - onTransportActive()/onTransportIdle() are called by the frame-reader and stream-closing threads under
//    OkHttpServerTransport.lock (lines 816-819, 1094-1097 and 463-467).
// The manager keeps its state in plain fields (MaxConnectionIdleManager.java:39-44) and has no synchronization.
// In grpc-netty every call comes from the channel's event loop, so nothing is shared there.
import io.grpc.internal.MaxConnectionIdleManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val NEW = 0
private const val COMPLETED = 1
private const val CANCELLED = 2

/**
 * A scheduled task with the state machine of java.util.concurrent.FutureTask (JDK 17, FutureTask.java:160-161,
 * 228-231, 254-272): isDone() is `state != NEW`, and the state leaves NEW only after the task body has returned.
 */
class ManualFuture(private val task: Runnable) : ScheduledFuture<Any?> {
    private val state = AtomicInteger(NEW)

    fun runTask() {
        if (state.get() != NEW) return
        task.run()
        state.compareAndSet(NEW, COMPLETED)
    }

    override fun isDone(): Boolean = state.get() != NEW
    override fun isCancelled(): Boolean = state.get() == CANCELLED
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = state.compareAndSet(NEW, CANCELLED)
    override fun get(): Any? = null
    override fun get(timeout: Long, unit: TimeUnit): Any? = null
    override fun getDelay(unit: TimeUnit): Long = 0L
    override fun compareTo(other: Delayed): Int = 0
}

/** The timer service: schedule() only records the task; the test's timer thread runs it when "its delay has elapsed". */
class ManualScheduler : ScheduledExecutorService {
    private val tasks = arrayOfNulls<ManualFuture>(8) // guarded by this
    private var scheduled = 0                         // guarded by this
    private var taken = 0                             // guarded by this

    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
        val future = ManualFuture(command)
        synchronized(this) {
            tasks[scheduled] = future
            scheduled = scheduled + 1
        }
        return future
    }

    /** Next scheduled task in scheduling order; cancelled tasks are dropped (grpc sets removeOnCancelPolicy). */
    fun takeNext(): ManualFuture? = synchronized(this) {
        var next: ManualFuture? = null
        while (next == null && taken < scheduled) {
            val future = tasks[taken]!!
            taken = taken + 1
            if (!future.isCancelled()) next = future
        }
        next
    }

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by MaxConnectionIdleManager")

    override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> = unsupported()
    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> = unsupported()
    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> = unsupported()
    override fun execute(command: Runnable): Unit = unsupported()
    override fun shutdown(): Unit = unsupported()
    override fun shutdownNow(): MutableList<Runnable> = unsupported()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = unsupported()
    override fun <T> submit(task: Callable<T>): Future<T> = unsupported()
    override fun <T> submit(task: Runnable, result: T): Future<T> = unsupported()
    override fun submit(task: Runnable): Future<*> = unsupported()
    override fun <T> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<Future<T>> = unsupported()
    override fun <T> invokeAll(tasks: MutableCollection<out Callable<T>>, timeout: Long, unit: TimeUnit): MutableList<Future<T>> = unsupported()
    override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>): T = unsupported()
    override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>, timeout: Long, unit: TimeUnit): T = unsupported()
}

/** Time does not advance during a scenario: the delays the manager computes are not what is being tested. */
class FrozenIdleTicker : MaxConnectionIdleManager.Ticker {
    override fun nanoTime(): Long = 0L
}

/** Stands for OkHttpServerTransport.shutdown(): the graceful GOAWAY. */
class CountingCloseJob(private val closes: AtomicInteger) : Runnable {
    override fun run() { closes.incrementAndGet() }
}

/** A started manager plus the three events a transport feeds into it. */
class IdleManagerHarness {
    private val scheduler = ManualScheduler()
    private val closes = AtomicInteger()
    private val manager = MaxConnectionIdleManager(1_000_000L, FrozenIdleTicker())

    init {
        manager.start(CountingCloseJob(closes), scheduler)
    }

    /** The first stream of the connection was created: OkHttpServerTransport calls this under its lock. */
    fun streamStarted() = manager.onTransportActive()

    /** The last stream of the connection was closed: OkHttpServerTransport calls this under its lock. */
    fun lastStreamClosed() = manager.onTransportIdle()

    /** The timer thread runs the next scheduled idle task; reports whether that run closed the connection. */
    fun timerFires(): String {
        val task = scheduler.takeNext() ?: return "no timer armed"
        val before = closes.get()
        task.runTask()
        return if (closes.get() > before) "connection closed" else "connection kept"
    }
}

/** Loads and initialises the classes (java.util.logging among them) outside the model checker. */
private fun warmUp() {
    val harness = IdleManagerHarness()
    harness.streamStarted()
    harness.lastStreamClosed()
    harness.timerFires()
    harness.timerFires()
}

/**
 * The connection had a call and is idle again, so the pending timer must re-arm instead of closing.
 * While the timer task does that, a new stream starts. Whatever the order, the next timer run finds an
 * active connection (or no timer at all) and must not close it.
 */
class MaxConnectionIdleActiveCloseTest {
    private val harness = IdleManagerHarness()

    @Operation(nonParallelGroup = "transport") fun streamStarted() = harness.streamStarted()
    @Operation(nonParallelGroup = "transport") fun lastStreamClosed() = harness.lastStreamClosed()
    @Operation(nonParallelGroup = "timer") fun timerFires(): String = harness.timerFires()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(MaxConnectionIdleActiveCloseTest::streamStarted)
                    actor(MaxConnectionIdleActiveCloseTest::lastStreamClosed)
                }
                parallel {
                    thread { actor(MaxConnectionIdleActiveCloseTest::streamStarted) }
                    thread { actor(MaxConnectionIdleActiveCloseTest::timerFires) }
                }
                post { actor(MaxConnectionIdleActiveCloseTest::timerFires) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * The connection has a call when the timer fires, and the call ends at the same moment.
 * Whatever the order, a timer must be armed afterwards, and its run closes the idle connection.
 */
class MaxConnectionIdleLostTimerTest {
    private val harness = IdleManagerHarness()

    @Operation(nonParallelGroup = "transport") fun streamStarted() = harness.streamStarted()
    @Operation(nonParallelGroup = "transport") fun lastStreamClosed() = harness.lastStreamClosed()
    @Operation(nonParallelGroup = "timer") fun timerFires(): String = harness.timerFires()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(MaxConnectionIdleLostTimerTest::streamStarted) }
                parallel {
                    thread { actor(MaxConnectionIdleLostTimerTest::lastStreamClosed) }
                    thread { actor(MaxConnectionIdleLostTimerTest::timerFires) }
                }
                post { actor(MaxConnectionIdleLostTimerTest::timerFires) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

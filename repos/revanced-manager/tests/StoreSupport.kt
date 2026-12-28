// ReVanced Manager @2a88257b — helpers of the Store tests (not a test).
//
// The Store (app/src/main/java/app/revanced/manager/data/redux/Redux.kt) runs its action runner on the scope it is
// given; in the app that is CoroutineScope(Dispatchers.Default) (SourceManager.kt:85-88), and the 200 ms idle timeout
// of the runner (Redux.kt:41) fires on kotlinx.coroutines' DefaultExecutor thread.
// The tests give it a scope whose dispatcher the test drives instead:
//  - runTasks() is the worker thread of Dispatchers.Default: it runs the coroutines dispatched so far;
//  - fireTimers() is the DefaultExecutor thread reaching the deadline of the pending timeouts.
// The dispatcher implements kotlinx.coroutines.Delay, so withTimeoutOrNull registers its timeout here
// (Delay.kt:149 `CoroutineContext.delay`, Timeout.kt:146) instead of starting the real DefaultExecutor thread.
@file:OptIn(InternalCoroutinesApi::class)

import app.revanced.manager.data.redux.Action
import app.revanced.manager.data.redux.ActionContext
import app.revanced.manager.data.redux.Store
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** A dispatcher and clock that the test drives: queued coroutines run in [runTasks], timeouts fire in [fireTimers]. */
class ManualDispatcher : CoroutineDispatcher(), Delay {
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val timers = ConcurrentLinkedQueue<Timer>()

    /** Number of coroutine resumptions and starts dispatched to this dispatcher so far. */
    val dispatched = AtomicInteger(0)

    private class Timer(val block: Runnable) : DisposableHandle {
        val disposed = AtomicBoolean(false)
        override fun dispose() = disposed.set(true)
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatched.incrementAndGet()
        tasks.add(block)
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) =
        throw UnsupportedOperationException("the Store never calls delay()")

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
        Timer(block).also { timers.add(it) }

    /** The worker thread: runs queued coroutines until the queue is empty. */
    fun runTasks() {
        while (true) (tasks.poll() ?: return).run()
    }

    /** The timer thread: every pending timeout reaches its deadline. */
    fun fireTimers() {
        while (true) {
            val t = timers.poll() ?: return
            if (!t.disposed.get()) t.block.run()
        }
    }

    /** Number of timeouts that are registered and neither fired nor disposed: 1 while the runner waits for actions. */
    fun pendingTimers(): Int {
        var n = 0
        for (t in timers) if (!t.disposed.get()) n++
        return n
    }
}

/** An action that appends [s] to the state. */
class Append(private val s: String) : Action<String> {
    override suspend fun ActionContext.execute(current: String): String = current + s
    override fun toString() = "Append($s)"
}

/**
 * Starts a suspending call from the current thread as a coroutine without a dispatcher (in the app, `dispatch` is
 * called from a view model's or the application's coroutine). The returned flag becomes true when the call completes:
 * at once, unless it suspends (the store's mutex is held: the thread that unlocks it completes the call).
 */
fun startSuspend(block: suspend () -> Unit): AtomicBoolean {
    val done = AtomicBoolean(false)
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result -> result.getOrThrow(); done.set(true) })
    return done
}

/** A store of strings on a [ManualDispatcher], whose actions append to the state. */
abstract class StoreUnderTest(val d: ManualDispatcher) {
    /** Starts `dispatch(Append(s))`; see [startSuspend]. */
    abstract fun dispatch(s: String): AtomicBoolean
    abstract fun state(): String

    /** Dispatches and checks that the call completed at once (no other thread holds the store's mutex). */
    fun dispatchNow(s: String) = check(dispatch(s).get()) { "dispatch($s) suspended" }
}

/** The app's Store (Redux.kt), unmodified. */
class OriginalStore(d: ManualDispatcher) : StoreUnderTest(d) {
    private val store = Store(CoroutineScope(d), "")
    override fun dispatch(s: String) = startSuspend { store.dispatch(Append(s)) }
    override fun state(): String = store.state.value
}

/** The test-only copy with the proposed fix (FixedStore.kt). */
class FixedStoreUnderTest(d: ManualDispatcher) : StoreUnderTest(d) {
    private val store = FixedStore(CoroutineScope(d), "")
    override fun dispatch(s: String) = startSuspend { store.dispatch(Append(s)) }
    override fun state(): String = store.state.value
}

/**
 * Explores every litmus program under [model] (at most [invocations] executions each) after one warm-up run on real
 * threads, so that no class is initialised inside the checked code. A program returns its outcome and throws on a
 * forbidden one; the exploration then stops at that execution and prints its graph. Fails at the end if any failed.
 * Pass non-capturing function references.
 */
fun exploreAll(model: Model, invocations: Int, vararg programs: Pair<String, () -> String>) {
    val problems = mutableListOf<String>()
    for ((name, program) in programs) {
        println("HUNT_LITMUS $name warm-up on real threads: ${program()}")
        val t0 = System.currentTimeMillis()
        val e = explore(model, invocations, stopOnException = true, block = program)
        val completed = e.values.size + e.exceptions.size
        println(
            "HUNT_LITMUS $name [$model] at most $invocations executions: exhausted=${e.exhausted} " +
                "completed=$completed in ${System.currentTimeMillis() - t0} ms"
        )
        println("  outcomes=${e.values.groupingBy { it }.eachCount()}")
        if (e.exceptions.isNotEmpty()) println("  exceptions=${e.exceptions.map { it.toString() }.toSet()}")
        println("  stats=${e.stats}")
        if (e.failure != null) println("  failure:\n${e.failure}")
        if (e.failure != null || e.exceptions.isNotEmpty() || completed == 0) problems += name
    }
    check(problems.isEmpty()) { "failed programs under $model: $problems" }
}

/** Runs every program under the classic model checker ([invocations] interleavings each); reports all, then fails. */
fun classicAll(invocations: Int, vararg programs: Pair<String, () -> String>) {
    val problems = mutableListOf<String>()
    for ((name, program) in programs) {
        println("HUNT_LITMUS $name warm-up on real threads: ${program()}")
        val t0 = System.currentTimeMillis()
        try {
            Lincheck.runConcurrentTest(invocations) { program() }
            println("HUNT_CLASSIC $name: $invocations invocations passed in ${System.currentTimeMillis() - t0} ms")
        } catch (e: Throwable) {
            println("HUNT_CLASSIC $name: FAIL in ${System.currentTimeMillis() - t0} ms\n$e")
            problems += name
        }
    }
    check(problems.isEmpty()) { "failed programs under classic: $problems" }
}

/** Prints the jar kotlinx.coroutines is loaded from: lib-first/…-1.10.2.jar (the app's version) must win over 1.7.3. */
fun printCoroutinesJar() {
    val cls = kotlinx.coroutines.Job::class.java
    println("HUNT_INFO kotlinx.coroutines.Job loaded from ${cls.protectionDomain?.codeSource?.location}")
}

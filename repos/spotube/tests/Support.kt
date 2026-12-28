// Helpers shared by the Spotube hunt tests (not a test).
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/** Prints the jar kotlinx.coroutines is loaded from: lib-first/…-1.11.0.jar must win over Lincheck's own 1.7.3. */
fun printCoroutinesJar() {
    val cls = kotlinx.coroutines.Job::class.java
    println("HUNT_INFO kotlinx.coroutines.Job loaded from ${cls.protectionDomain?.codeSource?.location}")
}

/** Completion of a coroutine started without a dispatcher: it runs on the thread that starts or resumes it. */
object PlainCompletion : Continuation<Unit> {
    override val context: CoroutineContext get() = EmptyCoroutineContext
    override fun resumeWith(result: Result<Unit>) {
        // The body records its own outcome; anything else escaping it (a checker Error included) is rethrown.
        result.exceptionOrNull()?.let { throw it }
    }
}

/**
 * Runs the suspending [body] on the current thread, without a dispatcher.
 * `startCoroutine` would create the coroutine object in `createCoroutineUnintercepted`, which Lincheck runs as an
 * ignored section (see repos/coroutines/tests/HuntSupport.kt); here the suspend lambda's own `invoke` creates it.
 * If the body suspends (a contended `Mutex`), the thread that resumes it runs the rest of the body.
 */
fun startHere(body: suspend () -> Unit) {
    val r = body.startCoroutineUninterceptedOrReturn(PlainCompletion)
    if (r !== COROUTINE_SUSPENDED) PlainCompletion.resumeWith(Result.success(Unit))
}

/** A `DataStore<Preferences>` in memory: `data` emits the current value, `updateData` replaces it by CAS. */
class MemoryPreferencesStore(initial: Preferences) : DataStore<Preferences> {
    private val current = AtomicReference(initial)

    override val data: Flow<Preferences> = object : Flow<Preferences> {
        override suspend fun collect(collector: FlowCollector<Preferences>) = collector.emit(current.get())
    }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        while (true) {
            val old = current.get()
            val new = transform(old)
            if (current.compareAndSet(old, new)) return new
        }
    }
}

/** Wall-clock budget of one test method (each `hunt-run` checker gets 120 s). */
class HuntBudget(private val millis: Long) {
    private val start = System.currentTimeMillis()
    fun remaining(): Long = millis - (System.currentTimeMillis() - start)
}

/**
 * Runs [program] under the classic model checker for up to [invocations] interleavings, in one call (one
 * instrumentation install), with a long invocation timeout for the first one, which instruments the classes.
 * A daemon timer raises a flag after [budgetMillis]; from then on the remaining invocations skip the program.
 * Returns the number of invocations that ran the program.
 */
fun classicWithin(budgetMillis: Long, invocations: Int, program: () -> Unit): Int {
    val outOfTime = java.util.concurrent.atomic.AtomicBoolean(false)
    val ran = java.util.concurrent.atomic.AtomicInteger(0)
    val timer = Thread { try { Thread.sleep(budgetMillis); outOfTime.set(true) } catch (_: InterruptedException) {} }
    timer.isDaemon = true
    timer.start()
    val start = System.currentTimeMillis()
    val settings = org.jetbrains.lincheck.LincheckSettings { modelChecking() }.apply { invocationTimeoutMs = 100_000 }
    org.jetbrains.lincheck.Lincheck.runConcurrentTest(invocations, settings, Runnable {
        if (!outOfTime.get()) {
            ran.incrementAndGet()
            program()
        }
    })
    timer.interrupt()
    println("HUNT_CLASSIC ${ran.get()} of $invocations invocations ran the program, in ${System.currentTimeMillis() - start} ms")
    return ran.get()
}

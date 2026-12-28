// Verifier of animeko (run 3): F2 (AtomicSingleTaskExecutor) without the classic checker. The test FAILS when the
// newest invoke is cancelled although nothing superseded it.
//
// Step by step, one thread. invoke has no suspension point between reading `_job` (SingleTaskExecutor.kt:70) and its
// CAS (line 86), so on one thread the previous invocation can only clear the slot (line 104) there if something runs
// it there. PauseAtInterceptorLookup is a coroutine context that behaves as EmptyCoroutineContext, except that the
// first lookup of the ContinuationInterceptor, line 74 (after line 70 has read `_job` and line 71 has cancelled the
// previous job, before the CAS), runs a pause: it lets the callers' dispatcher run what is queued, i.e. what another
// thread of a multi-threaded dispatcher would run in that window. The same scenarios without the pause, and with an
// empty pause, are the controls.
//
// Real threads. Caller A runs on its own dispatcher thread; its block waits on a CompletableDeferred. Thread "verify-A"
// completes it (A's block returns 1) while thread "verify-B" calls invoke { 2 } inside runBlocking, as a second caller
// on another thread would.
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import me.him188.ani.utils.coroutines.SingleTaskExecutor
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.random.Random

class VerifyStepDispatcher : CoroutineDispatcher() {
    private val tasks = java.util.ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(tasks) { tasks.addLast(block) }
    }
    fun runOne(): Boolean {
        val task = synchronized(tasks) { tasks.pollFirst() } ?: return false
        task.run()
        return true
    }
    fun drain() { while (runOne()) Unit }
}

class PauseAtInterceptorLookup(private val pause: () -> Unit) : CoroutineContext {
    private var paused = false
    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? {
        if (key == ContinuationInterceptor.Key && !paused) { paused = true; pause() }
        return null
    }
    override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R = initial
    override fun plus(context: CoroutineContext): CoroutineContext = context
    override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext = this
}

class VerifySingleTaskExecutorTest {
    private class Callers {
        val dispatcher = VerifyStepDispatcher()
        val scope = CoroutineScope(dispatcher)
        val executor = SingleTaskExecutor()
        var gate: CancellableContinuation<Int>? = null
        var a = "-"
        var b = "-"

        /** Invocation A: its block waits at [gate]. */
        fun startA() {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                a = try { "ok" + executor.invoke { suspendCancellableCoroutine<Int> { gate = it } } }
                catch (e: CancellationException) { "cancelled" }
            }
            dispatcher.drain()
        }

        /** Invocation B, block returns 2; [context] is passed as invoke's coroutineContext. */
        fun invokeB(context: CoroutineContext) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                b = try { "ok" + executor.invoke(context) { 2 } }
                catch (e: CancellationException) { "cancelled: ${e.message}" }
            }
        }

        fun outcome(): String { dispatcher.drain(); return "A=$a B=$b" }
    }

    /** B cancels running A; A's cancellation and A's finally run in B's window. */
    private fun cancelRace(pause: Boolean?): String = Callers().run {
        startA()
        invokeB(when (pause) {
            null -> EmptyCoroutineContext
            false -> PauseAtInterceptorLookup { }
            true -> PauseAtInterceptorLookup { dispatcher.drain() }
        })
        outcome()
    }

    /** A's block has returned; A's caller resumes and runs its finally in B's window. */
    private fun finishRace(pause: Boolean?): String = Callers().run {
        startA()
        gate!!.resume(1)
        check(dispatcher.runOne())   // A's block returns 1 and job A completes; A's caller's resumption is queued
        invokeB(when (pause) {
            null -> EmptyCoroutineContext
            false -> PauseAtInterceptorLookup { }
            true -> PauseAtInterceptorLookup { dispatcher.drain() }
        })
        outcome()
    }

    private fun realThreadsFinishRace(): Map<String, Int> {
        val aThread = Executors.newSingleThreadExecutor { r -> Thread(r, "caller-A-dispatcher").apply { isDaemon = true } }
        val aDispatcher = aThread.asCoroutineDispatcher()
        val racer = VerifyTwoThreads()
        val rnd = Random(20261212)
        val outcomes = sortedMapOf<String, Int>()
        var rounds = 0
        val t0 = System.nanoTime()
        while (rounds < 30_000 && System.nanoTime() - t0 < 25_000_000_000L) {
            rounds++
            val executor = SingleTaskExecutor()
            val gate = CompletableDeferred<Int>()
            val started = CountDownLatch(1)
            val a = AtomicReference("-")
            val callerA = CoroutineScope(aDispatcher).launch {
                a.set(try { "ok" + executor.invoke { started.countDown(); gate.await() } }
                      catch (e: CancellationException) { "cancelled" })
            }
            started.await()
            val sa = rnd.nextInt(0, 1500)
            val sb = rnd.nextInt(0, 1500)
            var b = "-"
            check(racer.race(
                a = { verifySpin(sa); gate.complete(1) },
                b = {
                    verifySpin(sb)
                    b = runBlocking {
                        try { "ok" + executor.invoke { 2 } } catch (e: CancellationException) { "cancelled: ${e.message}" }
                    }
                },
                timeoutMs = 10_000,
            ))
            runBlocking { callerA.join() }
            outcomes.merge("A=${a.get()} B=$b", 1, Int::plus)
        }
        racer.close()
        aThread.shutdown()
        println("F2 real threads (finish race): $rounds rounds in ${(System.nanoTime() - t0) / 1_000_000} ms")
        outcomes.forEach { (k, v) -> println("  $v x $k") }
        return outcomes
    }

    @Test
    fun verify() {
        val steps = linkedMapOf(
            "cancel race, no pause (control)" to cancelRace(null),
            "cancel race, empty pause (control)" to cancelRace(false),
            "cancel race, dispatcher runs in B's window" to cancelRace(true),
            "finish race, no pause (control)" to finishRace(null),
            "finish race, empty pause (control)" to finishRace(false),
            "finish race, dispatcher runs in B's window" to finishRace(true),
        )
        println("F2 step by step:")
        steps.forEach { (k, v) -> println("  $k: $v") }
        val real = realThreadsFinishRace()
        val badReal = real.filterKeys { "B=cancelled" in it }.values.sum()
        val badSteps = steps.filterValues { "B=cancelled" in it }.keys
        println("VERIFY_RESULT F2 stepByStepBad=${badSteps.size} realThreadsBad=$badReal/${real.values.sum()}")
        check(badSteps.isEmpty() && badReal == 0) {
            "the newest invoke was cancelled: step by step in $badSteps; on real threads $badReal times"
        }
    }
}

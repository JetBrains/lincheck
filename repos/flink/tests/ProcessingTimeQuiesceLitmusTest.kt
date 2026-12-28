// Flink 2.3.1 (flink-runtime) — ProcessingTimeServiceImpl.quiesce() against timers that fire at the same time.
//
// The wrapper around every timer callback (addQuiesceProcessingToCallback, ProcessingTimeServiceImpl.java:117-138)
// checks the volatile `quiesced` flag, increments `numRunningTimers`, checks the flag again ("double check to deal
// with the race condition"), runs the callback, decrements and completes the quiesce future if it was the last
// running timer of a quiesced service. quiesce() (lines 98-108) sets the flag and completes the future at once if no
// timer is running. A flag-then-check protocol between the timer thread and the quiescing thread.
// Contract (ProcessingTimeService.java:72-81): "the timers registered before are prevented from firing, but the
// timers in running are allowed to finish. If no timer is running, the quiesce-completed future is immediately
// completed and returned. Otherwise, the future returned will be completed when all running timers have finished."
//
// The TimerService is a fake that only records the wrapped callback; the test fires it on threads of its own
// (SystemProcessingTimeService fires it on its timer thread). The callback is the identity wrapper's target.
// Observed: whether the callback ran, whether the quiesce future is done after all threads ended, and whether the
// future was ever seen completed while a callback was running (the violation).
//
// Verdict: WRONG-TEST. All three checkers fail with 2 timers (out/logs/): timer A's wrapper decrements the counter to 0
// (line 134) and is about to read `quiesced`; timer B's wrapper increments, passes both checks and runs its callback;
// quiesce() sets the flag and sees one running timer; A's wrapper then reads the flag and completes the future while
// B's callback is still running. That needs two wrappers of one service running at once, and Flink never does it:
// the only TimerService of the streaming runtime, SystemProcessingTimeService, fires every timer on one thread
// (`new ScheduledTaskExecutor(1)`, SystemProcessingTimeService.java:77-79). The production shape, one timer thread
// against the quiescing thread, is ProcessingTimeQuiesceTest.
package org.apache.flink.streaming.runtime.tasks

import org.apache.flink.api.common.operators.ProcessingTimeService.ProcessingTimeCallback
import org.apache.flink.util.clock.Clock
import org.apache.flink.util.concurrent.NeverCompleteFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.concurrent.thread

/** A TimerService that records the callbacks it is asked to register and never fires them itself. */
class CapturingTimerService : TimerService {
    val captured = arrayOfNulls<ProcessingTimeCallback>(2)
    private var count = 0

    override fun registerTimer(timestamp: Long, target: ProcessingTimeCallback): ScheduledFuture<*> {
        captured[count++] = target
        return NeverCompleteFuture(0)
    }

    override fun getClock(): Clock = throw UnsupportedOperationException()
    override fun scheduleAtFixedRate(callback: ProcessingTimeCallback, initialDelay: Long, period: Long): ScheduledFuture<*> =
        throw UnsupportedOperationException()
    override fun scheduleWithFixedDelay(callback: ProcessingTimeCallback, initialDelay: Long, period: Long): ScheduledFuture<*> =
        throw UnsupportedOperationException()
    override fun quiesce(): CompletableFuture<Void> = throw UnsupportedOperationException()
    override fun isTerminated(): Boolean = false
    override fun shutdownService() {}
    override fun shutdownServiceUninterruptible(timeoutMs: Long): Boolean = true
}

/** What the callbacks and the quiescing thread observe. */
class QuiesceObservation {
    val running = AtomicInteger()
    val ran = AtomicInteger()
    @Volatile var future: CompletableFuture<Void>? = null
    @Volatile var violation = false

    fun callback(): ProcessingTimeCallback = ProcessingTimeCallback { _ ->
        running.incrementAndGet()
        if (future?.isDone == true) violation = true
        ran.incrementAndGet()
        running.decrementAndGet()
    }
}

/** Fires [timers] registered callbacks on threads of their own while another thread quiesces the service. */
fun quiesceAgainstFiringTimers(timers: Int): String {
    val timerService = CapturingTimerService()
    val service = ProcessingTimeServiceImpl(timerService, Function { it })
    val o = QuiesceObservation()
    var i = 0
    while (i < timers) {
        service.registerTimer(10L, o.callback())
        i++
    }
    val first = timerService.captured[0]!!
    val second = timerService.captured[1]
    val t1 = thread { first.onProcessingTime(10L) }
    val t2 = if (second != null) thread { second.onProcessingTime(10L) } else null
    val quiescer = thread {
        val f = service.quiesce()
        o.future = f
        if (f.isDone && o.running.get() > 0) o.violation = true
    }
    t1.join()
    t2?.join()
    quiescer.join()
    return "ran=${o.ran.get()} doneAfter=${o.future!!.isDone} violation=${o.violation}"
}

class ProcessingTimeQuiesceLitmusTest {
    private fun allowed(timers: Int): Set<String> {
        val s = HashSet<String>()
        var r = 0
        while (r <= timers) {
            s.add("ran=$r doneAfter=true violation=false")
            r++
        }
        return s
    }

    private fun verify(timers: Int, model: Model, invocations: Int) {
        val e = explore(model, invocations) { quiesceAgainstFiringTimers(timers) }
        println("== $timers timer(s) under $model")
        println(e)
        println(e.stats)
        System.out.flush()
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(allowed(timers).containsAll(e.distinctValues)) { "outcomes ${e.distinctValues}" }
    }

    private fun all(model: Model) {
        verify(1, model, 5_000)
        verify(2, model, 5_000)
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(5_000) {
            val outcome = quiesceAgainstFiringTimers(1)
            check(outcome in allowed(1)) { outcome }
        }
        Lincheck.runConcurrentTest(5_000) {
            val outcome = quiesceAgainstFiringTimers(2)
            check(outcome in allowed(2)) { outcome }
        }
    }
    @Test fun sc() = all(Model.SC)
    @Test fun jmm() = all(Model.JMM)
}

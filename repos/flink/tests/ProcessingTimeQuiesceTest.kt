// Flink 2.3.1 (flink-runtime) — ProcessingTimeServiceImpl.quiesce() against timers fired the way Flink fires
// them: one after the other on a single timer thread (SystemProcessingTimeService, `new ScheduledTaskExecutor(1)`,
// SystemProcessingTimeService.java:77-79), while another thread quiesces the service (StreamTask's shutdown path).
//
// The wrapper around every timer callback (addQuiesceProcessingToCallback, ProcessingTimeServiceImpl.java:117-138)
// and quiesce() (lines 100-111) share the volatile `quiesced` flag and the AtomicInteger `numRunningTimers`.
// Contract (ProcessingTimeService.java:72-81): "If no timer is running, the quiesce-completed future is immediately
// completed and returned. Otherwise, the future returned will be completed when all running timers have finished."
// The fake TimerService and the observation are those of ProcessingTimeQuiesceLitmusTest, whose two concurrent timer
// threads Flink never uses.
package org.apache.flink.streaming.runtime.tasks

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Function
import kotlin.concurrent.thread

/** Two registered timers fire one after the other on one timer thread while another thread quiesces the service. */
fun quiesceAgainstTimerThread(): String {
    val timerService = CapturingTimerService()
    val service = ProcessingTimeServiceImpl(timerService, Function { it })
    val o = QuiesceObservation()
    service.registerTimer(10L, o.callback())
    service.registerTimer(10L, o.callback())
    val first = timerService.captured[0]!!
    val second = timerService.captured[1]!!
    val timerThread = thread {
        first.onProcessingTime(10L)
        second.onProcessingTime(10L)
    }
    val quiescer = thread {
        val f = service.quiesce()
        o.future = f
        if (f.isDone && o.running.get() > 0) o.violation = true
    }
    timerThread.join()
    quiescer.join()
    return "ran=${o.ran.get()} doneAfter=${o.future!!.isDone} violation=${o.violation}"
}

class ProcessingTimeQuiesceTest {
    private val allowed = setOf(
        "ran=0 doneAfter=true violation=false",
        "ran=1 doneAfter=true violation=false",
        "ran=2 doneAfter=true violation=false",
    )

    private fun verify(model: Model) {
        val e = explore(model, invocations = 5_000) { quiesceAgainstTimerThread() }
        println("== one timer thread under $model")
        println(e)
        println(e.stats)
        System.out.flush()
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(allowed.containsAll(e.distinctValues)) { "outcomes ${e.distinctValues}" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(5_000) {
        val outcome = quiesceAgainstTimerThread()
        check(outcome in allowed) { outcome }
    }
    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

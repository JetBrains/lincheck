// ParSeq 4.0.1 — com.linkedin.parseq.internal.SerialExecutor, the per-plan executor that runs the tasks of a plan.
// Its Javadoc (SerialExecutor.java:25-29) promises: "1. Only one Runnable may be executed at a time
// 2. The completion of a Runnable happens-before the execution of the next Runnable".
// The runnables and the deactivation listener ("executed sequentially with respect to other Runnables",
// SerialExecutor.java:212-216) touch only PLAIN fields of a Probe, so a lost happens-before edge shows up under the
// relaxed model as a lost update, and an overlap as a set busy flag. The underlying executor runs the loop in the
// calling thread, as a direct executor would. Package com.linkedin.parseq.internal: DeactivationListener is
// package-private.
package com.linkedin.parseq.internal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import kotlin.concurrent.thread

class Probe {
    @JvmField var busy = false
    @JvmField var overlaps = 0
    @JvmField var runs = 0
    @JvmField var mask = 0
    @JvmField var deactivations = 0
    @JvmField var errors = 0
}

class ProbeRunnable(private val probe: Probe, private val bit: Int) : PrioritizableRunnable {
    override fun run() {
        val p = probe
        if (p.busy) p.overlaps++
        p.busy = true
        p.runs++
        p.mask = p.mask or bit
        p.busy = false
    }
}

class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

class ErrorCounter(private val probe: Probe) : UncaughtExceptionHandler {
    override fun uncaughtException(error: Throwable) { probe.errors++ }
}

class DeactivationProbe(private val probe: Probe) : SerialExecutor.DeactivationListener {
    override fun deactivated() {
        val p = probe
        if (p.busy) p.overlaps++
        p.deactivations++
    }
}

data class Outcome(val runs: Int, val mask: Int, val overlaps: Int, val deactivated: Boolean, val errors: Int)

/**
 * The checking thread submits [first] runnables while a second thread submits one; the second thread is joined
 * before the plain probe is read.
 * [drain]: DrainingExecutorLoop (Engine's default) or NonDrainingExecutorLoop;
 * [fifo]: FIFOPriorityQueue (PriorityBlockingQueue) or LIFOBiPriorityQueue (ConcurrentLinkedDeque, Engine's default).
 */
fun serialScenario(drain: Boolean, fifo: Boolean, first: Int): Outcome {
    val probe = Probe()
    val queue: SerialExecutor.TaskQueue<PrioritizableRunnable> =
        if (fifo) FIFOPriorityQueue<PrioritizableRunnable>() else LIFOBiPriorityQueue<PrioritizableRunnable>()
    val executor = SerialExecutor(DirectExecutor(), ErrorCounter(probe), DeactivationProbe(probe), queue, drain, null)
    val other = thread { executor.execute(ProbeRunnable(probe, 4)) }
    executor.execute(ProbeRunnable(probe, 1))
    if (first > 1) executor.execute(ProbeRunnable(probe, 2))
    other.join()
    return Outcome(probe.runs, probe.mask, probe.overlaps, probe.deactivations > 0, probe.errors)
}

class SerialExecutorLitmusTest {
    // Two runnables, one per thread. A first run with three threads and 3000 executions per variant timed out under
    // sc and jmm (out/logs/timeout-3threads-3000inv/); with two threads the draining loop over LIFOBiPriorityQueue
    // was explored exhaustively, but the PriorityBlockingQueue (ReentrantLock) behind FIFOPriorityQueue timed out
    // (out/logs/nondraining-fifo-timeout/), so sc and jmm check the non-draining loop over LIFOBiPriorityQueue and
    // the FIFO queue is left to classic.
    private val expected = Outcome(2, 5, 0, true, 0)

    private fun verify(label: String, e: Exploration<Outcome>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(expected)) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun both(model: Model) {
        verify("draining+LIFOBi", explore(model, invocations = 1000) { serialScenario(true, false, 1) })
        verify("nonDraining+LIFOBi", explore(model, invocations = 1000) { serialScenario(false, false, 1) })
    }

    @Test fun sc() = both(Model.SC)
    @Test fun jmm() = both(Model.JMM)

    @Test fun classic() {
        val e = expected
        Lincheck.runConcurrentTest(3000) { val o = serialScenario(true, false, 1); check(o == e) { "draining+LIFOBi: $o" } }
        Lincheck.runConcurrentTest(3000) { val o = serialScenario(false, false, 1); check(o == e) { "nonDraining+LIFOBi: $o" } }
        Lincheck.runConcurrentTest(3000) { val o = serialScenario(false, true, 1); check(o == e) { "nonDraining+FIFO: $o" } }
    }

    companion object {
        init {
            // Load and initialise the executor, both loops and both queues outside the checker.
            serialScenario(true, false, 2)
            serialScenario(false, true, 1)
            serialScenario(true, true, 1)
            serialScenario(false, false, 1)
        }
    }
}

// Halo 2.28.0-beta.3 — DefaultQueue, the reconcile queue of every DefaultController: producers (watchers, requeues)
// add requests at any time, one worker takes and finishes them. Checked for linearizability.
package run.halo.app.extension.controller

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * `add(r, d)` is what the watchers (`addImmediately`, d = 0) and the worker's retry (`add`, d > 0) do. The worker's
 * operations form one non-parallel group, as with `workerCount = 1` (the ControllerBuilder default): `take` only
 * calls the blocking `DefaultQueue.take()` when the head of the delay queue is ready, so it never blocks (no other
 * thread removes entries, and the clock only moves forward); `done` finishes the oldest request taken and not done.
 */
@Param(name = "req", gen = IntGen::class, conf = "1:2")
@Param(name = "delay", gen = IntGen::class, conf = "0:1")
class DefaultQueueTest {
    private val clock = ManualClock()
    private val queue = DefaultQueue<String>(clock, Duration.ZERO)
    private val inFlight = java.util.ArrayDeque<String>()

    @Operation fun add(@Param(name = "req") r: Int, @Param(name = "delay") d: Int): Boolean =
        queue.add(entry("r$r", 10L * d, clock))

    @Operation fun advance() = clock.advance(10)

    @Operation(nonParallelGroup = "worker")
    fun take(): String? {
        val head = queue.peek() ?: return null
        if (head.getDelay(TimeUnit.MILLISECONDS) > 0) return null
        val r = queue.take().entry
        inFlight.addLast(r)
        return r
    }

    @Operation(nonParallelGroup = "worker")
    fun done(): String? {
        val r = inFlight.pollFirst() ?: return null
        queue.done(r)
        return r
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { warmUpQueue() }
    }
}

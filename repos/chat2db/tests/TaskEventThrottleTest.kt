// Chat2DB @96428d5a — TaskEventThrottle: the per-code rate limiter of task events (CAS on a ConcurrentHashMap),
// with a manual clock, checked for linearizability under the three checkers.
package ai.chat2db.community.domain.core.impl.task

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

/** A nanosecond clock that only moves when the test says so. */
class ManualNanoClock : LongSupplier {
    val now = AtomicLong()
    override fun getAsLong(): Long = now.get()
}

/**
 * The class promises "at most one entry per code and interval" and "Instances are safe to share between the threads
 * that produce events for one task" (TaskEventThrottle.java:8-11). The interval is 1 ms; `advance` moves the clock by
 * 0.6 ms, so two advances open a new interval.
 */
@Param(name = "code", gen = IntGen::class, conf = "0:1")
class TaskEventThrottleTest {
    private val clock = ManualNanoClock()
    private val throttle = TaskEventThrottle(1L, clock)

    @Operation fun tryAcquire(@Param(name = "code") code: Int): Boolean = throttle.tryAcquire(CODES[code])
    @Operation fun advance() { clock.now.addAndGet(600_000L) }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        private val CODES = arrayOf("EXPORT_PROGRESS", "IMPORT_PROGRESS")
    }
}

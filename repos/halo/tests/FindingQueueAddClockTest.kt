// Halo 2.28.0-beta.3 — DefaultQueue.addImmediately reads the clock before it takes the queue's lock: when the clock
// ticks in between and another thread adds the same request, the request ends up twice in the delay queue.
package run.halo.app.extension.controller

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class FindingQueueAddClockTest {
    private val clock = ManualClock()
    private val queue = DefaultQueue<String>(clock, Duration.ZERO)

    /** What ExtensionWatcher does on every add/update/delete event (ExtensionWatcher.java:28-55). */
    @Operation fun addImmediately(r: Int): Boolean = queue.addImmediately("r$r")

    @Operation fun advance(ms: Int) = clock.advance(ms.toLong())

    /** Entries in the delay queue (`DelayQueue.size()`, exact: it takes the delay queue's lock). */
    @Operation fun entries(): Long = queue.size()

    // Sequentially exactly one addImmediately(2) returns true and the queue holds one entry for r2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingQueueAddClockTest::addImmediately, 2) }
                    thread {
                        actor(FindingQueueAddClockTest::advance, 10)
                        actor(FindingQueueAddClockTest::addImmediately, 2)
                    }
                }
                post { actor(FindingQueueAddClockTest::entries) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { warmUpQueue() }
    }
}

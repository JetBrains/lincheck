// Halo 2.28.0-beta.3 — DefaultQueue with two workers: a request that waits for a delayed retry and is then added again
// for immediate processing sits twice in the delay queue, and the second worker takes it while the first one is
// still reconciling it.
package run.halo.app.extension.controller

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

class FindingQueueDuplicateTakeTest {
    private val clock = ManualClock()
    private val queue = DefaultQueue<String>(clock, Duration.ZERO)
    private val reconciling: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The worker's retry (`add`, DefaultController.java:225) or a watcher event (`addImmediately`, delay 0). */
    @Operation fun add(delayMs: Int): Boolean = queue.add(entry("r", delayMs.toLong(), clock))

    @Operation fun advance(ms: Int) = clock.advance(ms.toLong())

    /**
     * One pass of `DefaultController.Worker.run` (DefaultController.java:167-196): take a request, reconcile it,
     * call `done`. The reconciler only records that it runs; a second worker reconciling the same request at the same
     * time is reported in the result.
     */
    @Operation fun work(): String {
        val r = queue.take().entry
        val alone = reconciling.add(r)
        if (alone) reconciling.remove(r)
        queue.done(r)
        return if (alone) r else "$r (while another worker reconciles $r)"
    }

    // Request r waits for a retry 10 ms ahead; a watcher event adds it for now; the clock reaches the retry time.
    // Two workers then take one entry each: there are two entries, so neither take blocks.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial {
                    actor(FindingQueueDuplicateTakeTest::add, 10)
                    actor(FindingQueueDuplicateTakeTest::add, 0)
                    actor(FindingQueueDuplicateTakeTest::advance, 10)
                }
                parallel {
                    thread { actor(FindingQueueDuplicateTakeTest::work) }
                    thread { actor(FindingQueueDuplicateTakeTest::work) }
                }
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

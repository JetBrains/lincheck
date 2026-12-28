// dataease/dataease @ 22b2fe0 — ExportTaskExecutionService: whether a cancelled queued export task is ever drained
// depends on a race with submit(). cancel() of a QUEUED handle calls future.cancel(false)
// (ExportTaskExecutionService.java:159-165), so the pool never runs the wrapper whose finally sets handle.exited
// (lines 56-73), and drainCompleted() (lines 108-118) never removes the handle; only when cancel() runs before
// submit() has stored handle.future (line 74) does the wrapper run, see tryStart() fail and mark the handle exited.
import io.dataease.exportCenter.manage.ExportTaskExecutionService
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections

class FindingExportQueuedCancelTest {
    private val pool = ManualPool()
    private val service: ExportTaskExecutionService = ExportSupport.service(pool)
    private val task = Runnable { }

    @Operation fun submit(id: Int): String { service.submit(id.toString(), task); return "ok" }
    @Operation fun cancel(id: Int): String = service.cancel(id.toString()).name
    /** The pool's worker: runs every queued task. */
    @Operation fun runQueued(): Int = pool.runQueued()
    @Operation fun drain(): String { val done = service.drainCompleted(); Collections.sort(done); return done.toString() }
    @Operation fun active(): Int = service.activeCount()

    // Export task 2 is submitted while the user cancels it; afterwards the pool runs and the scheduler drains.
    // Sequentially: cancel() first -> NOT_FOUND, the task runs, drain() = [2], active() = 0; submit() first ->
    // QUEUED_CANCELLED, the task never runs, drain() = [], active() = 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingExportQueuedCancelTest::submit, 2) }
                    thread { actor(FindingExportQueuedCancelTest::cancel, 2) }
                }
                post {
                    actor(FindingExportQueuedCancelTest::runQueued)
                    actor(FindingExportQueuedCancelTest::drain)
                    actor(FindingExportQueuedCancelTest::active)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * No concurrency at all: a task cancelled while it waits in the queue is never drained, and its handle stays
     * registered after the pool has processed the whole queue.
     */
    @Test fun sequentialLeak() {
        val pool = ManualPool()
        val service = ExportSupport.service(pool)
        service.submit("2", Runnable { })
        val cancelled = service.cancel("2")
        val ran = pool.runQueued()
        val drained = service.drainCompleted()
        val handle = service.get("2")
        println("HUNT_SEQUENTIAL cancel=$cancelled ran=$ran drained=$drained active=${service.activeCount()} " +
            "state=${handle?.state} exited=${handle?.exited} futureCancelled=${handle?.future?.isCancelled}")
        check(cancelled == ExportTaskExecutionService.CancelResult.QUEUED_CANCELLED)
        // The documented outcome would be drained = [2] and active = 0.
        check(drained.isEmpty() && service.activeCount() == 1 && handle != null && !handle.exited) {
            "the leak did not reproduce"
        }
        // A later drain, after any number of pool runs, still does not return it.
        pool.runQueued()
        check(service.drainCompleted().isEmpty() && service.activeCount() == 1)
        println("HUNT_SEQUENTIAL leak confirmed: the cancelled queued handle is never drained")
    }
}

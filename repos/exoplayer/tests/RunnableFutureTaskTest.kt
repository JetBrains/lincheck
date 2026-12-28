// ExoPlayer 2.19.1 (exoplayer-common) — com.google.android.exoplayer2.util.RunnableFutureTask: ExoPlayer's own
// RunnableFuture, built from two ConditionVariables (started, finished), a cancel lock and plain fields for the
// result, the exception, the work thread and the canceled flag (RunnableFutureTask.java:41-49). The downloaders run
// every download step through it (ProgressiveDownloader.java:109, SegmentDownloader.java:341, 486).
// One worker thread runs the task (an executor runs a task once); any thread may cancel it and ask isCancelled().
// cancel(false): the interrupt of cancel(true) only reaches the worker inside doWork(), which returns at once here.
// isDone() and get() are left out of this test: after a cancel() that returns true while doWork() runs, both report
// a task that is not done (finding F1, FindingRunnableFutureTaskCancelTest), and that would end every random run.
// The test checks what remains: cancel() succeeds at most once, before the task has finished, and isCancelled()
// (a plain read of `canceled`, line 115) agrees with it.
// getNowOf() is get(0, ms): ConditionVariable.block(0) returns isOpen without waiting (ConditionVariable.java:103-105).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Future.get(0, ms) as a result value. */
fun getNowOf(task: AnswerTask): String =
    try {
        "value=" + task.get(0, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        "timeout"
    } catch (e: CancellationException) {
        "cancelled"
    } catch (e: ExecutionException) {
        "failed"
    }

class RunnableFutureTaskTest {
    private val task = AnswerTask()

    @Operation(nonParallelGroup = "worker") fun runTask() = task.run()
    @Operation fun cancel(): Boolean = task.cancel(false)
    @Operation fun isCancelled(): Boolean = task.isCancelled

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

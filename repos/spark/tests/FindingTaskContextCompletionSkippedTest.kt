// Apache Spark 4.3.0 — org.apache.spark.TaskContextImpl: task completion while a kill thread runs the failure
// listeners (an interrupt listener threw). One of the two kinds of listeners is never run.
// invokeListeners() lets one thread at a time invoke listeners (listenerInvocationThread, TaskContextImpl.scala:
// 349-359); a thread that finds another one registered returns at once (line 352), and the registered thread only
// drains its own stack (lines 361-374). markInterrupted() turns a failing interrupt listener into markTaskFailed()
// (lines 438-448), which runs the failure listeners through invokeListeners(); markTaskCompleted() runs the
// completion listeners through it too (line 237). Whichever of the two threads comes second returns without running
// its listeners, and nobody runs them later.
// Contract: completion listeners are "called in all situations - success, failure, or cancellation"; failure
// listeners are "executed on task failure (which includes completion listener failure ...)"
// (TaskContext.scala:117-118, 168-169). Known upstream: SPARK-60222 (apache/spark#59663, master ff82f3a67e, not in
// a release) describes and fixes exactly this. TaskContextFixedTest runs the same scenario on the master version.
import org.apache.spark.TaskContext
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** One completion listener C, one failure listener F and one interrupt listener I that throws. */
abstract class CompletionVsKillScenario(private val ctx: TaskContext) {
    private val recorder = Recorder(1)

    init {
        ctx.addTaskCompletionListener(recorder.completion(0))
        ctx.addTaskFailureListener(recorder.failure(0))
        ctx.addTaskInterruptListener(recorder.failingInterrupt(0))
    }

    /** The task thread: Task.run ends with markTaskCompleted (Task.scala, runTaskWithListeners). */
    @Operation fun markTaskCompleted() = ctx.markTaskCompleted(Spark.none())

    /** A kill thread: Task.kill calls markInterrupted. */
    @Operation fun markInterrupted() = ctx.markInterrupted("killed")

    /** Which listeners ran; called after the parallel part. */
    @Operation fun listenersRun(): String = recorder.summary(listOf("C"), listOf("F"), listOf("I"))

    protected fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(CompletionVsKillScenario::markTaskCompleted) }
                    thread { actor(CompletionVsKillScenario::markInterrupted) }
                }
                post { actor(CompletionVsKillScenario::listenersRun) }
            }
        }
    }
}

class FindingTaskContextCompletionSkippedTest : CompletionVsKillScenario(Spark.taskContext(0)) {
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Spark.warmUpTaskContext(Spark.taskContext(99)) }
    }
}

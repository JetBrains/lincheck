// Apache Spark 4.3.0 — org.apache.spark.TaskContextImpl: a completion listener throws while another thread adds a
// completion listener to the completed task. The failure listener is never run, or listeners run concurrently, or
// the other thread runs (and gets the exception of) the task's own failing listener.
// When a listener throws, invokeListeners() clears listenerInvocationThread without the lock
// (TaskContextImpl.scala:415), calls markTaskFailed() and re-registers in a finally (lines 420-424). A thread that
// adds a completion listener in that window (completed is already true, lines 125-138) registers itself and drains
// the completion stack; markTaskFailed() then finds it registered and returns without running the failure
// listeners (line 352). There is a second window between `completed = true` (line 225) and the registration of the
// completing thread (line 357).
// Contract: "Listeners are guaranteed to execute sequentially" (TaskContext.scala:124); failure listeners are
// "executed on task failure (which includes completion listener failure, if the task body did not already fail)"
// (TaskContext.scala:168-169). Known upstream: SPARK-60222 (apache/spark#59663, master ff82f3a67e, not in a
// release), "a failing listener does not let another thread take over the listeners".
import org.apache.spark.TaskContext
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Completion listeners C0 and C1 (C1, added last, runs first and throws) and one failure listener F. */
abstract class FailingCompletionVsLateListenerScenario(private val ctx: TaskContext) {
    private val recorder = Recorder(3)

    init {
        ctx.addTaskCompletionListener(recorder.completion(0))
        ctx.addTaskCompletionListener(recorder.failingCompletion(1))
        ctx.addTaskFailureListener(recorder.failure(0))
    }

    /** The task thread ends the task; C1's failure makes it throw TaskCompletionListenerException. */
    @Operation fun markTaskCompleted() = ctx.markTaskCompleted(Spark.none())

    /** Another thread of the task (e.g. a Python writer thread) adds a completion listener C2. */
    @Operation fun addTaskCompletionListener() { ctx.addTaskCompletionListener(recorder.completion(2)) }

    /** Which listeners ran and whether two ran at the same time; called after the parallel part. */
    @Operation fun listenersRun(): String = recorder.summary(listOf("C0", "C1", "C2"), listOf("F"))

    protected fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FailingCompletionVsLateListenerScenario::markTaskCompleted) }
                    thread { actor(FailingCompletionVsLateListenerScenario::addTaskCompletionListener) }
                }
                post { actor(FailingCompletionVsLateListenerScenario::listenersRun) }
            }
        }
    }
}

class FindingTaskContextFailureListenerLostTest : FailingCompletionVsLateListenerScenario(Spark.taskContext(0)) {
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Spark.warmUpTaskContext(Spark.taskContext(99)) }
    }
}

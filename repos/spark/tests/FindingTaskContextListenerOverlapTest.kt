// Verifier's check of F3's second effect under the classic checker: in TaskContextImpl 4.3.0 two completion
// listeners run at the same time. Same listeners and threads as FindingTaskContextFailureListenerLostTest, but both
// operations swallow the TaskCompletionListenerException and the post part reports only whether two completion or
// failure listeners overlapped, so the broken serialisation is the only failure the checker can report.
// Window: when C1 throws, invokeListeners() clears listenerInvocationThread without the lock (TaskContextImpl.scala:415);
// the other thread's addTaskCompletionListener() (completed is true, lines 126-138) claims the slot (lines 349-358)
// and drains the completion stack, while the first thread keeps popping the same stack (line 374): it never checks
// that it still holds the slot.
// Contract: "Listeners are guaranteed to execute sequentially." (TaskContext.scala:124)
import org.apache.spark.TaskContext
import org.apache.spark.util.TaskCompletionListenerException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Completion listeners C0 and C1 (C1, added last, runs first and throws) and one failure listener F. */
abstract class ListenerOverlapScenario(private val ctx: TaskContext) {
    private val recorder = Recorder(3)

    init {
        ctx.addTaskCompletionListener(recorder.completion(0))
        ctx.addTaskCompletionListener(recorder.failingCompletion(1))
        ctx.addTaskFailureListener(recorder.failure(0))
    }

    /** The task thread ends the task; whichever thread runs C1 gets its exception, which is ignored here. */
    @Operation fun markTaskCompleted() {
        try { ctx.markTaskCompleted(Spark.none()) } catch (e: TaskCompletionListenerException) { }
    }

    /** Another thread of the task adds a completion listener C2. */
    @Operation fun addTaskCompletionListener() {
        try { ctx.addTaskCompletionListener(recorder.completion(2)) } catch (e: TaskCompletionListenerException) { }
    }

    /** Whether two completion or failure listeners ran at the same time; called after the parallel part. */
    @Operation fun overlap(): Boolean = recorder.summary(listOf("C0", "C1", "C2"), listOf("F")).endsWith("overlap=true")

    protected fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 4000
            addCustomScenario {
                parallel {
                    thread { actor(ListenerOverlapScenario::markTaskCompleted) }
                    thread { actor(ListenerOverlapScenario::addTaskCompletionListener) }
                }
                post { actor(ListenerOverlapScenario::overlap) }
            }
        }
    }
}

class FindingTaskContextListenerOverlapTest : ListenerOverlapScenario(Spark.taskContext(0)) {
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Spark.warmUpTaskContext(Spark.taskContext(99)) }
    }
}

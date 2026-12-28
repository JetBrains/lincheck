// Helpers shared by the Spark tests: task contexts for BlockInfoManager, listeners that record what ran, and a
// warm-up that initialises Spark's Logging (slf4j without a provider: NOP) outside the model checker.
import org.apache.spark.TaskContext
import org.apache.spark.TaskContextImpl
import org.apache.spark.resource.ResourceInformation
import org.apache.spark.util.TaskCompletionListener
import org.apache.spark.util.TaskFailureListener
import org.apache.spark.util.TaskInterruptListener
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

object Spark {
    fun cpus(): scala.math.BigDecimal = scala.math.`BigDecimal$`.`MODULE$`.apply(1)

    fun noResources(): scala.collection.immutable.Map<String, ResourceInformation> =
        scala.collection.immutable.`Map$`.`MODULE$`.empty()

    fun none(): scala.Option<Throwable> = scala.Option.apply(null)

    /** The same context as `withTaskId` of Spark's BlockInfoManagerSuite (no memory manager, no metrics). */
    fun taskContext(taskAttemptId: Long): TaskContextImpl =
        TaskContextImpl(0, 0, 0, taskAttemptId, 0, 1, null, Properties(), null, null, cpus(), noResources())

    /** `TaskContext.withTaskContext`: the thread-local context that BlockInfoManager reads the task id from. */
    fun <T> withTask(ctx: TaskContext, f: () -> T): T {
        org.apache.spark.`TaskContext$`.`MODULE$`.setTaskContext(ctx)
        val result = try { f() } finally { org.apache.spark.`TaskContext$`.`MODULE$`.unset() }
        return result
    }

    /** Initialises Logging, the listener exception classes and the scala collections used on the listener paths. */
    fun warmUpTaskContext(ctx: TaskContext) {
        val r = Recorder(2)
        ctx.addTaskCompletionListener(r.completion(0))
        ctx.addTaskCompletionListener(r.failingCompletion(1))
        ctx.addTaskFailureListener(r.failure(0))
        ctx.addTaskInterruptListener(r.failingInterrupt(0))
        try { ctx.markTaskCompleted(none()) } catch (e: RuntimeException) { /* the failing completion listener */ }
        ctx.markInterrupted("warm-up")
        check(r.summary(listOf("C0", "C1"), listOf("F")).startsWith("C0=1 C1=1 F=1")) { r.summary(listOf("C0", "C1"), listOf("F")) }
    }
}

/**
 * Listeners that count how often they ran. Completion and failure listeners also check that no other completion or
 * failure listener runs at the same time ("Listeners are guaranteed to execute sequentially", TaskContext.scala:124).
 * Interrupt listeners are left out of that check: TaskContextImpl runs them on purpose outside the serialisation of
 * `invokeListeners()` (TaskContextImpl.scala:300-305).
 */
class Recorder(n: Int) {
    private val completions = IntArray(n)
    private val failures = IntArray(n)
    private val interrupts = IntArray(n)
    private val active = AtomicInteger()
    @Volatile private var overlap = false

    private fun serialised(body: () -> Unit) {
        if (active.incrementAndGet() > 1) overlap = true
        try { body() } finally { active.decrementAndGet() }
    }

    fun completion(i: Int) = object : TaskCompletionListener {
        override fun onTaskCompletion(context: TaskContext) = serialised { completions[i]++ }
    }

    fun failingCompletion(i: Int) = object : TaskCompletionListener {
        override fun onTaskCompletion(context: TaskContext) =
            serialised { completions[i]++; throw IllegalStateException("completion listener C$i failed") }
    }

    fun failure(i: Int) = object : TaskFailureListener {
        override fun onTaskFailure(context: TaskContext, error: Throwable) = serialised { failures[i]++ }
    }

    fun failingInterrupt(i: Int) = object : TaskInterruptListener {
        override fun onTaskInterrupted(context: TaskContext, reason: String) {
            interrupts[i]++
            throw IllegalStateException("interrupt listener I$i failed")
        }
    }

    /** E.g. "C0=1 C1=1 F=1 I=1 overlap=false"; read only after the parallel part. */
    fun summary(completionNames: List<String>, failureNames: List<String>, interruptNames: List<String> = emptyList()): String {
        val sb = StringBuilder()
        for (i in completionNames.indices) sb.append(completionNames[i]).append('=').append(completions[i]).append(' ')
        for (i in failureNames.indices) sb.append(failureNames[i]).append('=').append(failures[i]).append(' ')
        for (i in interruptNames.indices) sb.append(interruptNames[i]).append('=').append(interrupts[i]).append(' ')
        sb.append("overlap=").append(overlap)
        return sb.toString()
    }
}

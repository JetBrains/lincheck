// vert.x 5.2.3 — io.vertx.core.impl.TaskQueue ("A task queue that always run all tasks in order"), the queue
// behind ordered executeBlocking and worker contexts. Its state is declared "// @protectedby tasks", but the
// runner writes `currentThread` and `currentTask` outside `synchronized (tasks)` (TaskQueue.java:85-86 before a
// task, lines 94-95 in the `finally` after it), while close() reads them under the lock (lines 235-236) from
// the closing thread and returns them as CloseResult.activeThread() / activeTask().
// io.vertx.core.impl.WorkerTaskQueue.shutdown (called by ContextImpl.close()) interrupts activeThread() and then
// calls activeTask().onCompletion(..): it relies on the two being consistent.
//
// Litmus program (an assertion over outcomes, not linearizability): one task is queued, a worker thread runs
// the queue's runner, another thread closes the queue. close() must report either no active task at all or an
// active thread together with its task.
import io.vertx.core.impl.TaskQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/** The executor of the program: it keeps the runner the queue hands over; the program's worker thread runs it. */
class CapturingExecutor : Executor {
    @JvmField var runner: Runnable? = null

    override fun execute(command: Runnable) {
        runner = command
    }
}

const val CLOSE_IDLE = "activeThread=false activeTask=false"
const val CLOSE_ACTIVE = "activeThread=true activeTask=true"

fun closeVsRunner(): String {
    val queue = TaskQueue()
    val executor = CapturingExecutor()
    queue.execute(Runnable { }, executor)       // one task; the queue hands its runner to the executor
    val runner = executor.runner!!
    val worker = thread { runner.run() }        // the worker-pool thread: TaskQueue.run()
    val result = try {
        val closed = queue.close()              // the closing thread, as in WorkerTaskQueue.shutdown
        "activeThread=${closed.activeThread() != null} activeTask=${closed.activeTask() != null}"
    } catch (e: NullPointerException) {
        "NullPointerException in close()"
    }
    worker.join()
    return result
}

class TaskQueueCloseLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("closeVsRunner", model, problems, 20_000, { closeVsRunner() }, { it == CLOSE_IDLE || it == CLOSE_ACTIVE })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        val problems = Problems()
        classicLitmus("closeVsRunner", problems, 10_000) {
            val outcome = closeVsRunner()
            check(outcome == CLOSE_IDLE || outcome == CLOSE_ACTIVE) { "outcome not allowed: $outcome" }
        }
        problems.failIfAny()
    }

    companion object {
        init {
            // Static initialisers (vert.x logging behind TaskQueue.LOGGER) and the code path once on the plain
            // JVM, before a checker is attached.
            println("WARMUP closeVsRunner=${closeVsRunner()}")
        }
    }
}

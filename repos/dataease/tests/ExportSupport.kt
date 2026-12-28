// dataease/dataease @ 22b2fe0 — test support for io.dataease.exportCenter.manage.ExportTaskExecutionService.
import io.dataease.exportCenter.manage.ExportTaskExecutionService
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A ThreadPoolExecutor that never starts a thread: `execute` (which `submit` calls with the `FutureTask`) queues the
 * task, and `runQueued` runs the queue on the calling thread, in order, as the single worker of a pool would.
 */
class ManualPool : ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, ArrayBlockingQueue(1)) {
    private val pending = ArrayList<Runnable>()

    override fun execute(command: Runnable) {
        synchronized(pending) { pending.add(command) }
    }

    fun runQueued(): Int {
        var ran = 0
        while (true) {
            val next = synchronized(pending) { if (pending.isEmpty()) null else pending.removeAt(0) } ?: break
            next.run()
            ran++
        }
        // ThreadPoolExecutor.runWorker clears a cancellation interrupt before the worker takes its next task.
        Thread.interrupted()
        return ran
    }
}

object ExportSupport {
    /** `ExportTaskExecutionService.executor` is private and normally created by the Spring `@PostConstruct` `init()`. */
    private val EXECUTOR: VarHandle = MethodHandles
        .privateLookupIn(ExportTaskExecutionService::class.java, MethodHandles.lookup())
        .findVarHandle(ExportTaskExecutionService::class.java, "executor", ThreadPoolExecutor::class.java)

    init {
        // Initialise the service class (its static slf4j logger) outside the checked executions.
        service(ManualPool())
    }

    fun service(pool: ThreadPoolExecutor): ExportTaskExecutionService =
        ExportTaskExecutionService().also { EXECUTOR.set(it, pool) }
}

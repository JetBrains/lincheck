// grpc-core 1.85.1 — io.grpc.internal.SerializingExecutor: "Executor ensuring that all Runnable tasks
// submitted are executed in order using the provided Executor, and serially such that no two will ever be
// running at the same time." Built from a ConcurrentLinkedQueue and a volatile runState (CAS through an
// AtomicIntegerFieldUpdater) with a flag-then-check protocol: a submitter adds its task and then tries
// STOPPED -> RUNNING; the running thread sets STOPPED and then looks at the queue again
// (SerializingExecutor.java:93-146). The delegate `executor` is a plain, non-final field (line 62) that a task
// may replace through setExecutor ("Only call this from this SerializingExecutor Runnable, so that the
// executor is immediately visible to this SerializingExecutor executor").
import io.grpc.internal.SerializingExecutor
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/** Runs the command on the calling thread. */
class CallerRunsExecutor : Executor {
    override fun execute(command: Runnable) {
        command.run()
    }
}

/** Runs the command on the calling thread and records, in the unsynchronized log, that it was used. */
class LoggingCallerRunsExecutor(private val log: PlainLog, private val id: Int) : Executor {
    override fun execute(command: Runnable) {
        log.append(id)
        command.run()
    }
}

/** A task that moves the serializing executor to another delegate, as the setExecutor contract allows. */
class SwitchDelegate(
    private val serializing: SerializingExecutor,
    private val next: Executor,
    private val log: PlainLog,
    private val id: Int,
) : Runnable {
    override fun run() {
        serializing.setExecutor(next)
        log.append(id)
    }
}

class SerializingExecutorLitmusTest {
    /** Two threads submit one task each: both run, one after the other, the second sees the first one's writes. */
    private fun twoExecutes(model: Model): Exploration<Int> = explore(model, invocations = 8_000) {
        val log = PlainLog()
        val executor = SerializingExecutor(CallerRunsExecutor())
        val t1 = thread { executor.execute(Append(log, 1)) }
        val t2 = thread { executor.execute(Append(log, 2)) }
        t1.join(); t2.join()
        log.encode()
    }

    /**
     * Task 7 switches the delegate from executor 1 to executor 2 while another thread submits task 8.
     * The log holds the delegates used (1, 2) and the tasks run (7, 8) in order:
     * 1728 = task 7 first, task 8 dispatched through the new delegate; 187 = both in one run of the old
     * delegate; 1817 = task 8 first, each task dispatched through the old delegate before the switch.
     * Each of them may be followed by one more 2: a submitter whose task was already taken by the other
     * thread's run still wins STOPPED -> RUNNING afterwards and dispatches an empty run, through the delegate
     * that is current by then (the first version of this test forgot these three outcomes).
     * A 1 after the 7 would be a dispatch through the replaced delegate.
     */
    private fun switchDelegate(model: Model): Exploration<Int> = explore(model, invocations = 8_000) {
        val log = PlainLog()
        val first = LoggingCallerRunsExecutor(log, 1)
        val second = LoggingCallerRunsExecutor(log, 2)
        val executor = SerializingExecutor(first)
        val t1 = thread { executor.execute(SwitchDelegate(executor, second, log, 7)) }
        val t2 = thread { executor.execute(Append(log, 8)) }
        t1.join(); t2.join()
        log.encode()
    }

    /** Three tasks, two of them submitted by the same thread: task 1 runs before task 2. Bounded, not exhaustive. */
    private fun orderedExecutes(model: Model): Exploration<Int> = explore(model, invocations = 3_000) {
        val log = PlainLog()
        val executor = SerializingExecutor(CallerRunsExecutor())
        val t1 = thread { executor.execute(Append(log, 1)); executor.execute(Append(log, 2)) }
        val t2 = thread { executor.execute(Append(log, 3)) }
        t1.join(); t2.join()
        log.encode()
    }

    private fun verify(name: String, e: Exploration<Int>, allowed: Set<Int>) {
        println("== $name: allowed outcomes $allowed")
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$name: deadlock, failure or exception" }
        check(allowed.containsAll(e.distinctValues)) { "$name: outcomes ${e.distinctValues}, allowed $allowed" }
    }

    private fun runAll(model: Model) {
        // Load and initialise the classes once (logger, field updater), outside the model checker.
        val warmUpLog = PlainLog()
        val warmUp = SerializingExecutor(CallerRunsExecutor())
        warmUp.execute(SwitchDelegate(warmUp, LoggingCallerRunsExecutor(warmUpLog, 2), warmUpLog, 7))
        warmUp.execute(Append(warmUpLog, 8))

        verify("twoExecutes", twoExecutes(model), setOf(12, 21))
        verify("switchDelegate", switchDelegate(model), setOf(1728, 17282, 187, 1872, 1817, 18172))
        verify("orderedExecutes", orderedExecutes(model), setOf(123, 132, 312))
    }

    @Test fun sc() { runAll(Model.SC) }
    @Test fun jmm() { runAll(Model.JMM) }
}

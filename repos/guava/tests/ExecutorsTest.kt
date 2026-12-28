// Guava 33.8.0-jre — com.google.common.util.concurrent.SequentialExecutor and ExecutionSequencer.
//
// Both serialize tasks and promise a happens-before order between them:
//  - MoreExecutors.newSequentialExecutor: "Returns an Executor that runs each task executed sequentially,
//    such that no two tasks are running concurrently. ... Tasks execute with the same happens-before order
//    that the function calls to execute() that submitted those tasks had."
//  - ExecutionSequencer: "Serializes execution of tasks ... Tasks execute with the same happens-before order
//    that the function calls to submit and submitAsync that submitted those tasks had."
//
// The tasks of the tests append to a plain ArrayList that nothing else protects: if two tasks overlapped,
// or the second did not see the memory effects of the first, an element would be lost or the list corrupted.
// Both classes contain documented racy accesses to plain fields (SequentialExecutor.workerRunningState is
// read without the lock; ExecutionSequencer.latestTaskQueue, ThreadConfinedTaskQueue.thread and
// TaskNonReentrantExecutor.submitting are plain and "unsafely published").
import com.google.common.util.concurrent.ExecutionSequencer
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor

/**
 * The delegate executor only queues what it is given; `runDelegate` runs it in the calling thread, so the
 * worker of the SequentialExecutor runs in whichever test thread drains the delegate.
 * `snapshot` reads the list from inside a task and waits for it (some thread always runs it: the worker is
 * either running in another thread or queued in the delegate, which `snapshot` drains itself).
 */
@Param(name = "x", gen = IntGen::class, conf = "1:3")
class SequentialExecutorTest {
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val executor: Executor = MoreExecutors.newSequentialExecutor(Executor { pending.add(it) })
    private val log = ArrayList<Int>()

    @Operation fun execute(@Param(name = "x") x: Int) {
        executor.execute { log.add(x) }
    }

    @Operation fun runDelegate() {
        while (true) {
            val task = pending.poll() ?: return
            task.run()
        }
    }

    @Operation fun snapshot(): List<Int> {
        val result = SettableFuture.create<List<Int>>()
        executor.execute { result.set(ArrayList(log)) }
        runDelegate()
        return result.get()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Tasks are submitted either with the direct executor (they run inline in the thread that completes the
 * previous task: the re-entrant path of TaskNonReentrantExecutor) or with an executor that only queues
 * (they run in whichever thread drains the queue). Every operation drains the queue before it returns,
 * so every submitted task has run when all operations have returned.
 */
@Param(name = "x", gen = IntGen::class, conf = "1:3")
class ExecutionSequencerTest {
    private val sequencer = ExecutionSequencer.create()
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val queueing = Executor { pending.add(it) }
    private val log = ArrayList<Int>()

    private fun drain() {
        while (true) {
            val task = pending.poll() ?: return
            task.run()
        }
    }

    @Operation fun submitDirect(@Param(name = "x") x: Int) {
        sequencer.submit(Callable { log.add(x) }, MoreExecutors.directExecutor())
        drain()
    }

    @Operation fun submitQueued(@Param(name = "x") x: Int) {
        sequencer.submit(Callable { log.add(x) }, queueing)
        drain()
    }

    @Operation fun snapshot(): List<Int> {
        val result = sequencer.submit(Callable<List<Int>> { ArrayList(log) }, MoreExecutors.directExecutor())
        drain()
        return result.get()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

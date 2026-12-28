// ParSeq 4.0.1 — com.linkedin.parseq.BaseTask: the task state machine (an AtomicReference<State> moved by CAS
// INIT -> RUN -> PENDING -> DONE, or INIT/PENDING -> DONE by cancel) under concurrent contextRun, cancel and
// setPriority. A task may be reached through several plans ("this is possible when task was cancelled or has been
// executed multiple times", BaseTask.java:216), and cancel may come from any thread.
//
// RUN is documented as not cancellable and PENDING as cancellable (BaseTask.java:62-74), so cancel() == false while
// the task is still running and cancel() == true after run() has returned are both by design; the test therefore
// exposes the task's final state only to the validation function, which checks what must hold in every execution:
// run() executes at most once, at most one cancel succeeds, a successful cancel leaves the task failed with a
// CancellationException, and otherwise a run task is done with its value.
import com.linkedin.parseq.After
import com.linkedin.parseq.BaseTask
import com.linkedin.parseq.Cancellable
import com.linkedin.parseq.Context
import com.linkedin.parseq.EarlyFinishException
import com.linkedin.parseq.Exceptions
import com.linkedin.parseq.Task
import com.linkedin.parseq.internal.TaskLogger
import com.linkedin.parseq.promise.Promise
import com.linkedin.parseq.promise.Promises
import com.linkedin.parseq.trace.ShallowTraceBuilder
import com.linkedin.parseq.trace.TraceBuilder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.slf4j.helpers.NOPLogger
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A synchronous task: run() counts its executions and returns an already resolved promise. */
class CountingTask(private val runs: AtomicInteger) : BaseTask<Int>("counting") {
    override fun run(context: Context): Promise<out Int> {
        runs.incrementAndGet()
        return Promises.value(7)
    }
}

/** The part of a plan context that BaseTask.contextRun touches: a trace builder and a (silent) task logger. */
class TestContext : Context {
    private val trace = TraceBuilder(1024, "test", 0L)
    private val logger = TaskLogger(0L, 0L, NOPLogger.NOP_LOGGER, NOPLogger.NOP_LOGGER, NOPLogger.NOP_LOGGER)
    override fun getTraceBuilder(): TraceBuilder = trace
    override fun getTaskLogger(): TaskLogger = logger
    override fun createTimer(time: Long, unit: TimeUnit, task: Task<*>): Cancellable = throw UnsupportedOperationException()
    override fun run(vararg tasks: Task<*>) = throw UnsupportedOperationException()
    override fun runSideEffect(vararg tasks: Task<*>) = throw UnsupportedOperationException()
    override fun after(vararg promises: Promise<*>): After = throw UnsupportedOperationException()
    override fun getEngineProperty(key: String): Any? = null
    override fun getShallowTraceBuilder(): ShallowTraceBuilder = throw UnsupportedOperationException()
    override fun getPlanId(): Long = 0L
    override fun getPlanClass(): String = "test"
    override fun getTaskId(): Long = 0L
}

class BaseTaskStateTest {
    private val runs = AtomicInteger()
    private val cancelled = AtomicInteger()
    private val contextRuns = AtomicInteger()
    private val task = CountingTask(runs)
    private val context = TestContext()
    private val noPredecessors: Collection<Task<*>> = java.util.Collections.emptyList()

    @Operation fun contextRun() {
        contextRuns.incrementAndGet()
        task.contextRun(context, null, noPredecessors)
    }

    // An EarlyFinishException root reason keeps traceFailure from printing a stack trace (Exceptions.java:55-60).
    @Operation fun cancel(): Boolean {
        val ok = task.cancel(EarlyFinishException("cancel"))
        if (ok) cancelled.incrementAndGet()
        return ok
    }

    @Operation fun setPriority(@Param(gen = IntGen::class, conf = "2:3") priority: Int): Boolean = task.setPriority(priority)
    @Operation fun getPriority(): Int = task.priority

    @Validate fun consistentFinalState() {
        check(runs.get() <= 1) { "run() executed ${runs.get()} times" }
        check(cancelled.get() <= 1) { "cancel succeeded ${cancelled.get()} times" }
        if (cancelled.get() == 1) {
            check(task.isDone && task.isFailed && Exceptions.isCancellation(task.error)) { "cancelled task not failed with a cancellation" }
        } else if (contextRuns.get() > 0) {
            check(runs.get() == 1) { "task not run although contextRun was called and cancel never succeeded" }
            check(task.isDone && !task.isFailed && task.get() == 7) { "run task not done with its value" }
        } else {
            check(!task.isDone && runs.get() == 0) { "task resolved without contextRun or cancel" }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(BaseTaskStateTest::contextRun); actor(BaseTaskStateTest::cancel) }
                    thread { actor(BaseTaskStateTest::cancel); actor(BaseTaskStateTest::contextRun) }
                }
                post { actor(BaseTaskStateTest::getPriority) }
            }
            // Every custom scenario needs a post part: without one, the experimental checker runs the validation
            // function with no happens-before edge from the second thread (tool gap, see RESULT.md and
            // out/logs/toolgap-validate-without-post/).
            addCustomScenario {
                parallel {
                    thread { actor(BaseTaskStateTest::setPriority, 2); actor(BaseTaskStateTest::getPriority) }
                    thread { actor(BaseTaskStateTest::contextRun); actor(BaseTaskStateTest::getPriority) }
                }
                post { actor(BaseTaskStateTest::getPriority) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Initialise BaseTask, its State singletons, IdGenerator, Exceptions and the trace classes outside the checker.
            val none: Collection<Task<*>> = java.util.Collections.emptyList()
            val a = CountingTask(AtomicInteger())
            a.setPriority(2)
            a.contextRun(TestContext(), null, none)
            a.cancel(EarlyFinishException("warm-up"))
            val b = CountingTask(AtomicInteger())
            b.cancel(EarlyFinishException("warm-up"))
            b.contextRun(TestContext(), null, none)
            check(Exceptions.isCancellation(b.error) && a.get() == 7)
        }
    }
}

// ExoPlayer 2.19.1 (exoplayer-common) — RunnableFutureTask.cancel() returns true for a task whose doWork() is running,
// and the task then reports itself cancelled but not done: isCancelled() returns true, isDone() returns false and
// get(0, ms) times out.
// java.util.concurrent.Future.isDone(): "Completion may be due to normal termination, an exception, or cancellation --
// in all of these cases, this method will return true." (Java 8/11 also on cancel(): "After this method returns,
// subsequent calls to isDone will always return true.") cancel() sets `canceled` and, when a work thread is running,
// only interrupts it if asked to (RunnableFutureTask.java:93-99); `finished` is opened only when doWork() returns
// (line 136), and isDone() is finished.isOpen() (line 110).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRunnableFutureTaskCancelTest {
    private val task = AnswerTask()

    @Operation(nonParallelGroup = "worker") fun runTask() = task.run()
    @Operation fun cancel(): Boolean = task.cancel(false)
    @Operation fun isCancelled(): Boolean = task.isCancelled
    @Operation fun isDone(): Boolean = task.isDone
    @Operation fun getNow(): String = getNowOf(task)

    // The worker runs the task while another thread cancels it and then looks at it.
    // Sequentially: run first -> cancel false, not cancelled, done, value=42;
    // cancel first -> cancel true, cancelled, done, get throws CancellationException ("cancelled").
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRunnableFutureTaskCancelTest::runTask) }
                    thread {
                        actor(FindingRunnableFutureTaskCancelTest::cancel)
                        actor(FindingRunnableFutureTaskCancelTest::isCancelled)
                        actor(FindingRunnableFutureTaskCancelTest::isDone)
                        actor(FindingRunnableFutureTaskCancelTest::getNow)
                    }
                }
                post { actor(FindingRunnableFutureTaskCancelTest::getNow) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

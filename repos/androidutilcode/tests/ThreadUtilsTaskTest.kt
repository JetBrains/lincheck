// AndroidUtilCode @7b4caf9e — ThreadUtils.Task: the races that the lock in cancel() does cover.
// Control scenarios for FindingTaskCancelAfter*Test: cancel() against cancel() (both inside synchronized (state),
// ThreadUtils.java:1265-1268), cancel() against a run() that cannot start any more, and the state queries
// isCanceled()/isDone() (lines 1295-1301) against run() and cancel(). Expected to pass.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ThreadUtilsTaskTest {
    private val task = RecordingTask(fail = false).apply { setDeliver(DirectExecutor()) }

    @Operation fun run() = task.run()
    @Operation fun cancel() = task.cancel(false)
    @Operation fun isCanceled(): Boolean = task.isCanceled
    @Operation fun isDone(): Boolean = task.isDone
    @Operation fun callbacks(): String = task.outcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // Two threads cancel the same task: one onCancel, one onDone.
            addCustomScenario {
                parallel {
                    thread { actor(ThreadUtilsTaskTest::cancel); actor(ThreadUtilsTaskTest::isDone) }
                    thread { actor(ThreadUtilsTaskTest::cancel); actor(ThreadUtilsTaskTest::isCanceled) }
                }
                post { actor(ThreadUtilsTaskTest::callbacks) }
            }
            // The task already ran; two late cancels change nothing.
            addCustomScenario {
                initial { actor(ThreadUtilsTaskTest::run) }
                parallel {
                    thread { actor(ThreadUtilsTaskTest::cancel); actor(ThreadUtilsTaskTest::isCanceled) }
                    thread { actor(ThreadUtilsTaskTest::cancel); actor(ThreadUtilsTaskTest::isDone) }
                }
                post { actor(ThreadUtilsTaskTest::callbacks) }
            }
            // The task was cancelled before a pool thread picked it up; the run and a second cancel do nothing.
            addCustomScenario {
                initial { actor(ThreadUtilsTaskTest::cancel) }
                parallel {
                    thread { actor(ThreadUtilsTaskTest::run) }
                    thread { actor(ThreadUtilsTaskTest::cancel); actor(ThreadUtilsTaskTest::isCanceled) }
                }
                post { actor(ThreadUtilsTaskTest::callbacks) }
            }
            // State queries while the task runs.
            addCustomScenario {
                parallel {
                    thread { actor(ThreadUtilsTaskTest::run) }
                    thread { actor(ThreadUtilsTaskTest::isDone); actor(ThreadUtilsTaskTest::isCanceled) }
                }
                post { actor(ThreadUtilsTaskTest::callbacks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

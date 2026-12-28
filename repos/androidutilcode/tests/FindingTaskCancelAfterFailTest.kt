// AndroidUtilCode @7b4caf9e — ThreadUtils.Task: cancel() racing with a run() whose doInBackground throws delivers
// both onFail and onCancel (and onDone twice). cancel() checks the state and then sets CANCELLED inside
// synchronized (state) (ThreadUtils.java:1265-1268), but run() moves RUNNING -> EXCEPTIONAL with a lock-free CAS
// (line 1249) that the lock does not exclude: the CAS lands between cancel's check and its set.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTaskCancelAfterFailTest {
    private val task = RecordingTask(fail = true).apply { setDeliver(DirectExecutor()) }

    /** What a pool thread does with a task handed to ThreadUtils.executeBy* (ThreadUtils.java:952). */
    @Operation fun run() = task.run()

    /** `cancel(false)`: `ThreadUtils.cancel(task)` calls `cancel(true)`, which differs only by interrupting the runner. */
    @Operation fun cancel() = task.cancel(false)

    @Operation fun callbacks(): String = task.outcome()

    // A pool thread runs the task (doInBackground throws) while another thread cancels it; which callbacks ran?
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingTaskCancelAfterFailTest::run) }
                    thread { actor(FindingTaskCancelAfterFailTest::cancel) }
                }
                post { actor(FindingTaskCancelAfterFailTest::callbacks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

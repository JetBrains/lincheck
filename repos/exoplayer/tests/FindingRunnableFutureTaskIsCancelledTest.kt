// ExoPlayer 2.19.1 (exoplayer-common) — RunnableFutureTask.isCancelled(): two calls in one thread return true and then
// false while another thread cancels the task (minimized from RunnableFutureTaskTest's jmm failure).
// cancel() writes the plain field `canceled` under cancelLock (RunnableFutureTask.java:89-93); isCancelled() reads it
// plainly without the lock (line 115). Under the relaxed model the second read may take the initial value after the
// first read took the new one: read-read incoherence (CoRR) on a plain field. JAM21 allows it, the Arm model forbids
// it (herd/IsCancelledCorr.java.litmus, herd/IsCancelledCorr.litmus), so it is JMM-SPEC-ONLY, not a bug.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRunnableFutureTaskIsCancelledTest {
    private val task = AnswerTask()

    @Operation fun cancel(): Boolean = task.cancel(false)
    @Operation fun isCancelled(): Boolean = task.isCancelled

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingRunnableFutureTaskIsCancelledTest::isCancelled)
                        actor(FindingRunnableFutureTaskIsCancelledTest::isCancelled)
                    }
                    thread { actor(FindingRunnableFutureTaskIsCancelledTest::cancel) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

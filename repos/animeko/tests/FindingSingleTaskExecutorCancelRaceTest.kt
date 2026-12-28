// animeko @ 6e12644 — AtomicSingleTaskExecutor: a new invoke that cancels the running one is itself cancelled
// ("superseded by a new invocation") when the old invocation finishes its cancellation first. Neither block completes.
//
// invoke reads the current job (SingleTaskExecutor.kt:70), cancels it (line 71), creates its own job (lines 79-83)
// and then installs it with compareAndSet(previousJob, newJob) (line 86). The cancelled invocation, once its await
// throws, clears the slot in its finally block: compareAndSet(newJob, null) (line 104). If that runs between line 70
// and line 86, the new invocation's CAS fails and it takes the "newer invocation overshadowed us" branch
// (lines 106-109): it cancels its own job and throws CancellationException, although no newer invocation exists.
//
// A is running (its block waits). drain() (the dispatcher thread) || invokeB() (block returns 2); post: outcome().
// Sequential orders: drain, invokeB -> "A=cancelled B=ok2";  invokeB, drain -> "A=cancelled B=ok2".
// "A=cancelled B=cancelled" matches no order.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSingleTaskExecutorCancelRaceTest {
    private val f = ExecutorFixture()

    @Operation fun startA() = f.startA()
    @Operation fun drain() = f.drain()
    @Operation fun invokeB() = f.invokeB()
    @Operation fun outcome(): String = f.outcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingSingleTaskExecutorCancelRaceTest::startA) }
                parallel {
                    thread { actor(FindingSingleTaskExecutorCancelRaceTest::drain) }
                    thread { actor(FindingSingleTaskExecutorCancelRaceTest::invokeB) }
                }
                post { actor(FindingSingleTaskExecutorCancelRaceTest::outcome) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { ExecutorFixture.warmUp() }
    }
}

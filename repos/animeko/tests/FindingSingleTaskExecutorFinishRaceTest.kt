// animeko @ 6e12644 — AtomicSingleTaskExecutor: an invoke that starts while the previous invocation is completing
// normally is cancelled ("superseded by a new invocation") and its block never runs, although nothing superseded it.
//
// Same window as FindingSingleTaskExecutorCancelRaceTest: invoke reads the current job (SingleTaskExecutor.kt:70);
// the previous invocation completes and clears the slot in its finally block (line 104); the CAS at line 86 then
// fails and the new invocation cancels itself (lines 106-109). The code's own comment at line 86 names the race
// ("This CAS may fail, because of other thread executing step 6.") but handles it as if a newer invocation had won.
//
// A is running (its block waits). finishA() (A's block returns 1) || invokeB() (block returns 2); post: outcome().
// Sequential orders: finishA, invokeB -> "A=ok1 B=ok2";  invokeB, finishA -> "A=cancelled B=ok2".
// "A=ok1 B=cancelled" matches no order.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSingleTaskExecutorFinishRaceTest {
    private val f = ExecutorFixture()

    @Operation fun startA() = f.startA()
    @Operation fun finishA() = f.finishA()
    @Operation fun invokeB() = f.invokeB()
    @Operation fun outcome(): String = f.outcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingSingleTaskExecutorFinishRaceTest::startA) }
                parallel {
                    thread { actor(FindingSingleTaskExecutorFinishRaceTest::finishA) }
                    thread { actor(FindingSingleTaskExecutorFinishRaceTest::invokeB) }
                }
                post { actor(FindingSingleTaskExecutorFinishRaceTest::outcome) }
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

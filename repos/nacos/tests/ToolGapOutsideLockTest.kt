// Tool-gap probe: a ReentrantLock created (and used) before the model checker starts, shared by all executions,
// with a clock read inside the critical section — the shape of NacosDelayTaskExecuteEngine.removeTask() on the
// engine that NacosDelayTaskExecuteEngineTest creates once in its companion (the classic checker reported
// "The execution has hung": the waiting thread was really parked in AbstractQueuedSynchronizer.acquire while the
// lock holder was suspended by the checker before System.currentTimeMillis()).
// Expected: PASS under all three checkers; both increments are counted.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class ToolGapOutsideLockTest {
    private val counter = IntArray(1)

    @Operation fun inc(): Boolean {
        LOCK.lock()
        try {
            counter[0]++
            return System.currentTimeMillis() >= 0
        } finally {
            LOCK.unlock()
        }
    }

    @Operation fun count(): Int {
        LOCK.lock()
        try {
            return counter[0]
        } finally {
            LOCK.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapOutsideLockTest::inc) }
                    thread { actor(ToolGapOutsideLockTest::inc); actor(ToolGapOutsideLockTest::count) }
                }
                post { actor(ToolGapOutsideLockTest::count) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        val LOCK = ReentrantLock()

        init {
            LOCK.lock()
            LOCK.unlock()
        }
    }
}

// Verifier's control for ToolGapOutsideLockTest: the same operations and scenario, but the ReentrantLock is a field
// of the test instance, so it is allocated inside the run (a fresh lock per invocation) instead of once in a
// companion object before the run. If this passes under classic while ToolGapOutsideLockTest hangs, the hang depends
// on the lock being allocated (and used) before the run.
// Expected: PASS under all three checkers; both increments are counted.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class ToolGapOutsideLockControlTest {
    private val lock = ReentrantLock()
    private val counter = IntArray(1)

    @Operation fun inc(): Boolean {
        lock.lock()
        try {
            counter[0]++
            return System.currentTimeMillis() >= 0
        } finally {
            lock.unlock()
        }
    }

    @Operation fun count(): Int {
        lock.lock()
        try {
            return counter[0]
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapOutsideLockControlTest::inc) }
                    thread { actor(ToolGapOutsideLockControlTest::inc); actor(ToolGapOutsideLockControlTest::count) }
                }
                post { actor(ToolGapOutsideLockControlTest::count) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

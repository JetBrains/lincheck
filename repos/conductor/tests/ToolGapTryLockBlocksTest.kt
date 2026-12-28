// Tool gap (found with conductor's LocalOnlyLock): under sc/jmm, a contended ReentrantLock.tryLock can block.
// The integration build's API-level lock model (LockApi.kt, the TRY_LOCK branch of ManagedStrategy.processLockApiCall)
// runs a tryLock as "read the lock state; if it reads free, acquire the lock's monitor". When both threads read the state as free,
// the second one waits on the monitor instead of returning false; if the holder never unlocks, the run is reported as
// "The execution has hung". The real tryLock is a CAS on the state and never waits (the timed one with a timeout of 0
// returns false at once). Two threads each tryLock the same lock once and keep it: one must get true, the other false.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

@Param(name = "t", gen = ThreadIdGen::class)
class ToolGapTryLockBlocksTest {
    private val lock = ReentrantLock()

    @Operation fun tryLock(@Param(name = "t") t: Int): Boolean = lock.tryLock(0, TimeUnit.MILLISECONDS)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            sequentialSpecification = FirstTryLockWinsSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTryLockBlocksTest::tryLock, 1) }
                    thread { actor(ToolGapTryLockBlocksTest::tryLock, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** A lock that nobody releases: the first client gets it. */
class FirstTryLockWinsSpec {
    private var owner = -1

    fun tryLock(t: Int): Boolean {
        if (owner != -1 && owner != t) return false
        owner = t
        return true
    }
}

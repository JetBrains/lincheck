// RocketMQ 5.5.1 — org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl, used only through lock() and
// unlock(), as CommitLog does (CommitLog.java:1087-1143): two threads each run one critical section.
// The lock starts in the state from which the first unlock() switches it from the spin lock to the mutex
// (see adaptiveLockAboutToSwap in AdaptiveLockSwapTest.kt); unlock() calls swap() itself (line 99).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AdaptiveLockUnlockSwapTest {
    private val lock = adaptiveLockAboutToSwap()
    private var counter = 0

    /** lock(); try { critical section } finally { unlock() }: returns the counter value seen inside. */
    @Operation
    fun incrementUnderLock(): Int {
        lock.lock()
        try {
            val seen = counter
            counter = seen + 1
            return seen
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(AdaptiveLockUnlockSwapTest::incrementUnderLock) }
                    thread { actor(AdaptiveLockUnlockSwapTest::incrementUnderLock) }
                }
            }
        }
    }

    @Test fun classic() { warmUpAdaptiveLock(); Lincheck.runConcurrentTest(options(), this::class.java) }

    // Not run: lock() and swap() take an array index from LocalTime.now().getSecond() (wall clock), so the
    // event-structure checker, which replays executions event by event, cannot repeat one in the next second.
    @Test fun sc() { warmUpAdaptiveLock(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpAdaptiveLock(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

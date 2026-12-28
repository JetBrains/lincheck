// RocketMQ 5.5.1 — org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl, the commit-log put-message lock
// when `useABSLock` is set (CommitLog.java:150-153). It switches between a spin lock and a mutex in swap():
// swap() closes the gate `state`, waits until `currentThreadNum` is 0, replaces the plain field `adaptiveLock`
// and reopens the gate (lines 147-164). lock() checks the gate *before* it announces itself in
// `currentThreadNum` (lines 87 and 90) and then reads `adaptiveLock` (line 91).
//
// Scenario: one thread takes the lock around a critical section, the other calls swap(), which is what
// unlock() does after it has released the lock (line 99). The automatic swap in unlock() is switched off
// (setOpen(false)) only to keep the scenario small; AdaptiveLockUnlockSwapTest leaves it on.
import org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl
import org.apache.rocketmq.store.lock.BackOffSpinLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * A fresh lock in the state from which the next swap() replaces the spin lock by the mutex
 * (AdaptiveBackOffSpinLockImpl.java:128-134): the spin degree has reached its maximum of 10000, which is what
 * repeated adapt(true) calls under contention lead to, and a retreat is recorded for either one-second slot.
 * The public setters are used instead of real contention to reach this state deterministically.
 */
fun adaptiveLockAboutToSwap(): AdaptiveBackOffSpinLockImpl {
    val lock = AdaptiveBackOffSpinLockImpl()
    for (inner in lock.getLocks()) {
        if (inner is BackOffSpinLock) {
            inner.setOptimalDegree(10_000)
            inner.setNumberOfRetreat(0, 1)
            inner.setNumberOfRetreat(1, 1)
        }
    }
    return lock
}

/** Loads java.time (zone rules) and the lock classes before the checked executions start. */
fun warmUpAdaptiveLock() {
    val lock = adaptiveLockAboutToSwap()
    lock.lock()
    lock.unlock()
    lock.lock()
    lock.unlock()
}

class AdaptiveLockSwapTest {
    private val lock = adaptiveLockAboutToSwap().also { it.setOpen(false) }
    private var counter = 0

    /** The way CommitLog uses the lock: lock(); try { critical section } finally { unlock() }. */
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

    @Operation
    fun swap() = lock.swap()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 50_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(AdaptiveLockSwapTest::incrementUnderLock) }
                    thread { actor(AdaptiveLockSwapTest::swap) }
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

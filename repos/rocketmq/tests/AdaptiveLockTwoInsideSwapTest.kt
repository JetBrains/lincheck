// RocketMQ 5.5.1 — org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl: mutual exclusion.
// Follow-up of AdaptiveLockSwapTest / AdaptiveLockUnlockSwapTest (a thread that acquired the lock just before a
// swap releases a lock it does not hold): here the critical section counts its occupants, so that a second
// thread entering while the first one is still inside shows up in an operation result.
//
// Scenario: one thread enters the critical section; the other calls swap() (what unlock() does after it has
// released the lock, AdaptiveBackOffSpinLockImpl.java:99) and then enters the critical section itself.
// The automatic swap in unlock() is switched off (setOpen(false)) only to keep the scenario small;
// AdaptiveLockTwoInsideTest leaves it on.
import org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A critical section guarded by [lock] that counts the threads inside it. */
class CriticalSection(private val lock: AdaptiveBackOffSpinLockImpl) {
    private var inside = 0
    private var entries = 0

    /**
     * lock(); critical section; unlock(). Returns the number of threads found inside on entry:
     * always 0 if the lock provides mutual exclusion.
     */
    fun enter(): Int {
        lock.lock()
        val foundInside = inside
        inside = foundInside + 1
        entries++
        inside = inside - 1
        try {
            lock.unlock()
        } catch (e: IllegalMonitorStateException) {
            // unlock() of a thread whose lock was swapped away fails; AdaptiveLockSwapTest and
            // AdaptiveLockUnlockSwapTest report that. It is ignored here so that this test fails only when
            // two threads are inside the critical section at the same time.
        }
        return foundInside
    }
}

class AdaptiveLockTwoInsideSwapTest {
    private val lock = adaptiveLockAboutToSwap().also { it.setOpen(false) }
    private val section = CriticalSection(lock)

    @Operation
    fun enterCriticalSection(): Int = section.enter()

    @Operation
    fun swap() = lock.swap()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(AdaptiveLockTwoInsideSwapTest::enterCriticalSection) }
                    thread {
                        actor(AdaptiveLockTwoInsideSwapTest::swap)
                        actor(AdaptiveLockTwoInsideSwapTest::enterCriticalSection)
                    }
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

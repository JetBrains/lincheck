// RocketMQ 5.5.1 — org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl: mutual exclusion.
// Compiled but not run by the scouting pass (call budget used up); the lead agent ran it afterwards: classic FAIL.
//
// Same scenario as AdaptiveLockTwoInsideSwapTest, which passed its budget of 100,000 interleavings: the
// classic checker hands control to another thread at every pass of a read-only busy-wait loop (lock() and
// swap() each contain one), and the interleaving in which a second thread enters the critical section needs
// two further context switches inside the first thread's critical section. Here the critical section itself
// makes two passes of such a loop (poll() below, on a flag that is already set), so the checker reaches
// that interleaving without any further switch. In the lead's run `enter()` returned 1 for the second
// thread, i.e. it found the first thread inside the critical section.
import org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A critical section guarded by [lock] that counts the threads inside it and polls a flag while inside. */
class PollingCriticalSection(private val lock: AdaptiveBackOffSpinLockImpl) {
    private var inside = 0
    private var ready = true

    /** One pass of a busy-wait loop whose condition already holds. */
    private fun poll() {
        do {
            val isReady = ready
        } while (!isReady)
    }

    /**
     * lock(); critical section; unlock(). Returns the number of threads found inside on entry:
     * always 0 if the lock provides mutual exclusion.
     */
    fun enter(): Int {
        lock.lock()
        val foundInside = inside
        inside = foundInside + 1
        poll()
        poll()
        inside = inside - 1
        try {
            lock.unlock()
        } catch (e: IllegalMonitorStateException) {
            // See CriticalSection.enter() in AdaptiveLockTwoInsideSwapTest.kt.
        }
        return foundInside
    }
}

class AdaptiveLockTwoInsidePollTest {
    private val lock = adaptiveLockAboutToSwap().also { it.setOpen(false) }
    private val section = PollingCriticalSection(lock)

    @Operation
    fun enterCriticalSection(): Int = section.enter()

    @Operation
    fun swap() = lock.swap()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(AdaptiveLockTwoInsidePollTest::enterCriticalSection) }
                    thread {
                        actor(AdaptiveLockTwoInsidePollTest::swap)
                        actor(AdaptiveLockTwoInsidePollTest::enterCriticalSection)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpAdaptiveLock(); Lincheck.runConcurrentTest(options(), this::class.java) }

    // Not run: lock() and swap() call LocalTime.now(), whose result (wall clock) selects the array slot they use.
    @Test fun sc() { warmUpAdaptiveLock(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpAdaptiveLock(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

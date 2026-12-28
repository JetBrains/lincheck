// RocketMQ 5.5.1 — org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl: mutual exclusion, with the lock
// used only through lock() and unlock() (see CriticalSection in AdaptiveLockTwoInsideSwapTest.kt).
// One thread enters the critical section once, the other one twice; the first unlock() of an execution
// switches the lock from the spin lock to the mutex (see adaptiveLockAboutToSwap in AdaptiveLockSwapTest.kt).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AdaptiveLockTwoInsideTest {
    private val lock = adaptiveLockAboutToSwap()
    private val section = CriticalSection(lock)

    @Operation
    fun enterCriticalSection(): Int = section.enter()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 400_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(AdaptiveLockTwoInsideTest::enterCriticalSection) }
                    thread {
                        actor(AdaptiveLockTwoInsideTest::enterCriticalSection)
                        actor(AdaptiveLockTwoInsideTest::enterCriticalSection)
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

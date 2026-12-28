// failsafe 3.3.2 — Bulkhead: a tryAcquirePermit(Duration) that gives up leaves its waiter in the queue
// (BulkheadImpl.tryAcquirePermit(Duration) returns false without removing it), and the next releasePermit
// hands the released permit to that abandoned waiter: the permit is lost for good.
// Known upstream (failsafe-lib/failsafe#393). The bug needs no second thread, so the default sequential
// specification (the class itself) has it too: PermitCounterSpec states the documented behaviour instead.
import dev.failsafe.Bulkhead
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class FindingBulkheadAbandonedWaiterTest {
    private val zero: Duration = Duration.ZERO
    private val bulkhead: Bulkhead<Any?> = Bulkhead.of<Any?>(1)

    @Operation fun tryAcquirePermit(): Boolean = bulkhead.tryAcquirePermit()
    @Operation fun tryAcquirePermitZeroWait(): Boolean = bulkhead.tryAcquirePermit(zero)
    @Operation fun releasePermit() = bulkhead.releasePermit()

    // maxConcurrency 1: take the permit, fail to get a second one with a zero wait, then release the permit while
    // another caller asks for it; one more caller asks afterwards. Whatever the order, one of the two must get it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = PermitCounterSpec::class.java
            addCustomScenario {
                initial {
                    actor(FindingBulkheadAbandonedWaiterTest::tryAcquirePermit)
                    actor(FindingBulkheadAbandonedWaiterTest::tryAcquirePermitZeroWait)
                }
                parallel {
                    thread { actor(FindingBulkheadAbandonedWaiterTest::releasePermit) }
                    thread { actor(FindingBulkheadAbandonedWaiterTest::tryAcquirePermit) }
                }
                post { actor(FindingBulkheadAbandonedWaiterTest::tryAcquirePermit) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { FailsafeWarmUp.ensure() } }
}

/**
 * The documented behaviour of a bulkhead with maxConcurrency 1: a counter of free permits.
 * A call that does not get a permit, waiting or not, leaves nothing behind; releasePermit returns one permit.
 */
class PermitCounterSpec {
    private var permits = 1
    fun tryAcquirePermit(): Boolean = if (permits > 0) { permits--; true } else false
    fun tryAcquirePermitZeroWait(): Boolean = tryAcquirePermit()
    fun releasePermit() { if (permits < 1) permits++ }
}

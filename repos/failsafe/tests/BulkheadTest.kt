// failsafe 3.3.2 — Bulkhead (BulkheadImpl, maxConcurrency 2): a synchronized permit counter plus a list of
// waiting futures. tryAcquirePermit(Duration.ZERO) is the call BulkheadExecutor makes with the default
// maxWaitTime; it enqueues a waiter when no permit is free, and releasePermit hands its permit to that waiter.
import dev.failsafe.Bulkhead
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class BulkheadTest {
    private val zero: Duration = Duration.ZERO
    private val bulkhead: Bulkhead<Any?> = Bulkhead.of<Any?>(2)

    @Operation fun tryAcquirePermit(): Boolean = bulkhead.tryAcquirePermit()
    @Operation fun tryAcquirePermitZeroWait(): Boolean = bulkhead.tryAcquirePermit(zero)
    @Operation fun releasePermit() = bulkhead.releasePermit()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { FailsafeWarmUp.ensure() } }
}

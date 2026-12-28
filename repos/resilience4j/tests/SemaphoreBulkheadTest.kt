// resilience4j-bulkhead 2.4.0 — SemaphoreBulkhead without event consumers: a fair Semaphore of 2 permits.
// The event path of the bulkhead cannot be run under the event-structure checker (RESULT.md, tool gaps);
// its racy part is covered by EventProcessorTest.
import io.github.resilience4j.bulkhead.BulkheadConfig
import io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class SemaphoreBulkheadTest {
    private val bulkhead = SemaphoreBulkhead(
        "test",
        BulkheadConfig.custom().maxConcurrentCalls(2).maxWaitDuration(Duration.ZERO).build(),
    )

    @Operation fun tryAcquirePermission(): Boolean = bulkhead.tryAcquirePermission()
    @Operation fun releasePermission() = bulkhead.releasePermission()
    @Operation fun onComplete() = bulkhead.onComplete()
    @Operation fun availableConcurrentCalls(): Int = bulkhead.metrics.availableConcurrentCalls

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 20
            invocationsPerScenario = 2000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

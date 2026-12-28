// Lettuce 7.9.0 — LockFreeSlidingTimeWindowMetrics, the circuit breaker's lock-free time window
// (a port of Resilience4j's class of the same name): random scenarios with a manual clock.
// The class and its Clock are package-private, hence the package.
package io.lettuce.core.failover.metrics

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/** Clock advanced only by the test, in whole seconds (the window works on 1-second slices). */
internal class ManualNanoClock : Clock {
    private val nanos = AtomicLong(0)
    fun advanceOneSecond() { nanos.addAndGet(1_000_000_000L) }
    override fun monotonicTime(): Long = nanos.get()
}

internal fun render(s: MetricsSnapshot): String = "s=${s.successCount} f=${s.failureCount}"

class LockFreeSlidingTimeWindowMetricsTest {
    private val clock = ManualNanoClock()
    // Window of 2 seconds: Lettuce's default (CircuitBreakerConfig.DEFAULT_METRICS_WINDOW_SIZE).
    private val metrics = LockFreeSlidingTimeWindowMetrics(2, clock)

    @Operation fun recordSuccess() = metrics.recordSuccess()
    @Operation fun recordFailure() = metrics.recordFailure()
    @Operation fun getSnapshot(): String = render(metrics.snapshot)
    @Operation fun advanceOneSecond() = clock.advanceOneSecond()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

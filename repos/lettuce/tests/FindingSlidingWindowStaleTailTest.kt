// Lettuce 7.9.0 — LockFreeSlidingTimeWindowMetrics (window 2 s, the default of CircuitBreakerConfig):
// a thread that read the tail before a two-slice catch-up advances the window from that stale tail,
// appends a duplicate slice, and the call recorded at t = 2 s leaves the window at t = 3 s.
// The same scenario as the first run's Resilience4j finding F69 (the class is a port of Resilience4j's).
package io.lettuce.core.failover.metrics

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSlidingWindowStaleTailTest {
    private val clock = ManualNanoClock()
    private val metrics = LockFreeSlidingTimeWindowMetrics(2, clock)

    @Operation fun recordSuccess() = metrics.recordSuccess()
    @Operation fun recordFailure() = metrics.recordFailure()
    @Operation fun getSnapshot(): String = render(metrics.snapshot)
    @Operation fun advanceOneSecond() = clock.advanceOneSecond()

    // Clock at 2 s (two slices past the construction time); one call per thread; the snapshot at 3 s must hold both.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingSlidingWindowStaleTailTest::advanceOneSecond)
                    actor(FindingSlidingWindowStaleTailTest::advanceOneSecond)
                }
                parallel {
                    thread {
                        actor(FindingSlidingWindowStaleTailTest::recordSuccess)
                        actor(FindingSlidingWindowStaleTailTest::advanceOneSecond)
                    }
                    thread { actor(FindingSlidingWindowStaleTailTest::recordFailure) }
                }
                post { actor(FindingSlidingWindowStaleTailTest::getSnapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

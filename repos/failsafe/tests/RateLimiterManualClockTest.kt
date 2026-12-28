// failsafe 3.3.2 — RateLimiter, both kinds (RateLimiterImpl with BurstyRateLimiterStats / SmoothRateLimiterStats),
// through the non-waiting tryAcquirePermits(n) (maxWaitTime zero), with a stopwatch the test moves by hand.
// In package dev.failsafe.internal to reach the package-private RateLimiterImpl(config, Stopwatch) constructor.
// Replaces RateLimiterTest, which used the real stopwatch: Lincheck answers System.nanoTime() inside an
// execution with a fixed stub value, so elapsed time was negative there and real in the sequential run (WRONG-TEST).
// Bursty: 2 permits per 10 s period. Smooth: one permit every 10 s. advance() moves the clock by 5 s.
package dev.failsafe.internal

import dev.failsafe.RateLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

private class ManualStopwatch : RateLimiterStats.Stopwatch() {
    val time = AtomicLong()
    override fun elapsedNanos(): Long = time.get()
}

@Param(name = "permits", gen = IntGen::class, conf = "1:2")
class RateLimiterManualClockTest {
    private val clock = ManualStopwatch()
    private val bursty = RateLimiterImpl(RateLimiter.burstyBuilder<Any?>(2, PERIOD).build().config, clock)
    private val smooth = RateLimiterImpl(RateLimiter.smoothBuilder<Any?>(PERIOD).build().config, clock)

    @Operation fun burstyTryAcquire(@Param(name = "permits") n: Int): Boolean = bursty.tryAcquirePermits(n)
    @Operation fun smoothTryAcquire(@Param(name = "permits") n: Int): Boolean = smooth.tryAcquirePermits(n)
    @Operation fun advance() { clock.time.addAndGet(HALF_PERIOD_NANOS) }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        val PERIOD: Duration = Duration.ofSeconds(10)
        const val HALF_PERIOD_NANOS = 5_000_000_000L

        // Warm-up: class initialisers (Durations, Maths, the stats classes) run here, not inside an execution.
        init {
            try {
                val c = ManualStopwatch()
                val b = RateLimiterImpl(RateLimiter.burstyBuilder<Any?>(2, PERIOD).build().config, c)
                val s = RateLimiterImpl(RateLimiter.smoothBuilder<Any?>(PERIOD).build().config, c)
                b.tryAcquirePermits(2); b.tryAcquirePermit(); s.tryAcquirePermit(); s.tryAcquirePermits(2)
                c.time.addAndGet(3 * HALF_PERIOD_NANOS); b.tryAcquirePermit(); s.tryAcquirePermit()
            } catch (e: Throwable) {
                println("HUNT_NOTE warm-up failed: $e")
            }
        }
    }
}

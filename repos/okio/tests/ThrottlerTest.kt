// okio-jvm 3.18.2 — okio.Throttler: the rate configuration of a throttler shared by several sources and sinks.
// "Multiple Sources and Sinks can be attached to a single Throttler and they will be throttled as a group"
// (Throttler.kt:26-28). bytesPerSecond() writes the three settings under `lock` (Throttler.kt:64-73), but its
// default arguments `waitByteCount = this.waitByteCount` and `maxByteCount = this.maxByteCount`
// (Throttler.kt:61-62) are plain reads evaluated by the caller before the lock is taken.
//
// The internal constructor (fixed allocatedUntil) and the internal byteCountOrWaitNanos() are public in the
// bytecode and reached with the error suppression below, so that no wall clock is involved.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import okio.Throttler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.withLock

/** `now` for the probe: 10^5 s after allocatedUntil = 0, so no branch of byteCountOrWaitNanos mutates state. */
internal const val PROBE_NOW = -100_000_000_000_000L
internal const val PROBE_BYTES = 1_000_000_000_000L

/**
 * Encodes the throttler's (bytesPerSecond, waitByteCount, maxByteCount) without changing it:
 * with rate 0 it returns PROBE_BYTES (Throttler.kt:99); otherwise the idle time makes immediateBytes negative,
 * and it returns -(idle + (waitByteCount - maxByteCount) * 1e9 / bytesPerSecond) (Throttler.kt:117-126).
 */
internal fun probeThrottler(t: Throttler): Long = t.lock.withLock { t.byteCountOrWaitNanos(PROBE_NOW, PROBE_BYTES) }

@Param(name = "rate", gen = IntGen::class, conf = "1:2")
class ThrottlerTest {
    private val throttler = Throttler(0L)

    /** All three settings given explicitly: raise the limits. */
    @Operation fun configureLarge() = throttler.bytesPerSecond(1_000L, 300_000L, 400_000L)

    /** All three settings given explicitly: lower the limits. */
    @Operation fun configureSmall() = throttler.bytesPerSecond(1_000L, 1_000L, 2_000L)

    /** Only the rate: waitByteCount and maxByteCount keep their current values (default arguments). */
    @Operation fun setRate(@Param(name = "rate") rate: Int) = throttler.bytesPerSecond(rate * 1_000L)

    /** Reads the configuration under the lock. */
    @Operation fun probe(): Long = probeThrottler(throttler)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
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

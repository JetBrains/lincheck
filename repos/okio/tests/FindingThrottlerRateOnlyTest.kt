// okio-jvm 3.18.2 — okio.Throttler: bytesPerSecond(rate) throws IllegalArgumentException for a valid call
// when another thread reconfigures the throttler at the same time.
// The default arguments `this.waitByteCount` and `this.maxByteCount` (Throttler.kt:61-62) are read without the
// lock; the other thread's writes of both fields (Throttler.kt:70-71) can fall between the two reads, and the
// mixed pair fails `require(maxByteCount >= waitByteCount)` (Throttler.kt:67).
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import okio.Throttler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingThrottlerRateOnlyTest {
    private val throttler = Throttler(0L)

    /** Raises both limits: waitByteCount 8192 -> 300000, maxByteCount 262144 -> 400000. */
    @Operation fun configure() = throttler.bytesPerSecond(1_000L, 300_000L, 400_000L)

    /** Changes only the rate; the two limits keep their current values. */
    @Operation fun setRate() = throttler.bytesPerSecond(2_000L)

    // Every sequential order returns normally: setRate() either keeps (8192, 262144) or (300000, 400000).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingThrottlerRateOnlyTest::configure) }
                    thread { actor(FindingThrottlerRateOnlyTest::setRate) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

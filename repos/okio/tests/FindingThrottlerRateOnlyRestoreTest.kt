// okio-jvm 3.18.2 — okio.Throttler, same root cause as FindingThrottlerRateOnlyTest (F1), without an exception:
// bytesPerSecond(rate) reads the defaults `this.waitByteCount` and `this.maxByteCount` (Throttler.kt:61-62)
// before it takes the lock (Throttler.kt:64). If both reads come before a concurrent
// bytesPerSecond(1000, 4096, 200000) and the write (Throttler.kt:69-71) after it, the rate-only call puts the
// old limits back. T1's limits are chosen so that every mix of old and new values is valid (wait <= max):
// require (Throttler.kt:67) never fails here, and the only symptom is the final configuration.
// Verifier's test; probeThrottler() is defined in ThrottlerTest.kt.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import okio.Throttler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingThrottlerRateOnlyRestoreTest {
    private val throttler = Throttler(0L)

    /** Changes all three settings: limits 8192/262144 -> 4096/200000. */
    @Operation fun configure() = throttler.bytesPerSecond(1_000L, 4_096L, 200_000L)

    /** Changes only the rate; the two limits should keep their current values. */
    @Operation fun setRate() = throttler.bytesPerSecond(3_000L)

    /** The configuration as "rate/wait/max", decoded from probeThrottler() (ThrottlerTest.kt). */
    @Operation fun settings(): String {
        val p = probeThrottler(throttler)
        for (r in listOf(1_000L, 3_000L)) for (w in listOf(4_096L, 8_192L)) for (m in listOf(200_000L, 262_144L)) {
            // byteCountOrWaitNanos (Throttler.kt:101-126) with idle = 0 - PROBE_NOW and minByteCount = w.
            if (p == -((0L - PROBE_NOW) + (w - m) * 1_000_000_000L / r)) return "$r/$w/$m"
        }
        return "raw $p"
    }

    // Sequential orders: configure, setRate -> 3000/4096/200000; setRate, configure -> 1000/4096/200000.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingThrottlerRateOnlyRestoreTest::configure) }
                    thread { actor(FindingThrottlerRateOnlyRestoreTest::setRate) }
                }
                post { actor(FindingThrottlerRateOnlyRestoreTest::settings) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// log4j-core 2.26.1 — FixedDateFormat shared by two threads around midnight: one formats an event of
// 23:59:59.999, the other one of 00:00:00.000, while the cache still holds the earlier day.
// The cached date and the "midnight today" boundary are read outside the lock that updates them,
// so a thread can print the other day's date, or a time computed against the other day's midnight.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingFixedDateFormatMidnightTest {
    private val format = newFormatCachingDec8()

    /** An event created just before midnight and formatted a moment later: 2026-12-08 23:59:59,999. */
    @Operation fun formatBeforeMidnight(): String = format.format(MIDNIGHT - 1)

    /** An event of the new day: 2026-12-09 00:00:00,000. */
    @Operation fun formatMidnight(): String = format.format(MIDNIGHT)

    private fun options() = fixedDateFormatOptions {
        addCustomScenario {
            parallel {
                thread { actor(FindingFixedDateFormatMidnightTest::formatBeforeMidnight) }
                thread { actor(FindingFixedDateFormatMidnightTest::formatMidnight) }
            }
        }
    }

    @Test fun classic() { warmUpFixedDateFormat(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpFixedDateFormat(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpFixedDateFormat(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

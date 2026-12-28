// log4j-core 2.26.1 — FixedDateFormat (deprecated since 2.25.0; still the formatter of PatternLayout's %d when
// log4j2.instantFormatter=legacy, and the default one before 2.25.0). One instance is shared by all threads; it
// caches the formatted date of "today" in plain fields and the day boundaries in two volatile fields.
// Control: two threads format two timestamps of the same new day; the cache holds the previous day.
import org.apache.logging.log4j.core.util.datetime.FixedDateFormat
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.TimeZone

/** 2026-12-09T00:00:00Z in epoch milliseconds. */
const val MIDNIGHT = 1_796_774_400_000L

/** A `FixedDateFormat` for `yyyy-MM-dd HH:mm:ss,SSS` in UTC whose cache holds the day 2026-12-08. */
fun newFormatCachingDec8(): FixedDateFormat =
    FixedDateFormat.create(FixedDateFormat.FixedFormat.DEFAULT, TimeZone.getTimeZone("UTC"))
        .also { it.format(MIDNIGHT - 2) }

/**
 * Formats once outside the checker, so that class initialisation (FixedFormat, FastDateFormat, Calendar)
 * and the static FastDateFormat cache are done before the explored executions start.
 */
fun warmUpFixedDateFormat() {
    newFormatCachingDec8().format(MIDNIGHT)
}

/**
 * Settings shared by the FixedDateFormat tests: the Calendar code that recomputes the day boundaries has loops of
 * up to a few dozen iterations, which must not be taken for spin loops (Lincheck defects L24, L32).
 */
fun fixedDateFormatOptions(scenario: LincheckSettings.ScenarioGeneration.() -> Unit) = LincheckSettings {
    modelChecking {
        loopDetection {
            loopBound = 2000
            loopIterationsBeforeThreadSwitch = 1000
        }
    }
    scenarioGeneration {
        randomScenarios = 0
        invocationsPerScenario = 2000
        scenario()
    }
}

class FixedDateFormatInOrderTest {
    private val format = newFormatCachingDec8()

    /** 2026-12-09 00:00:00,000 */
    @Operation fun formatMidnight(): String = format.format(MIDNIGHT)

    /** 2026-12-09 00:00:00,001 */
    @Operation fun formatMidnightPlusOne(): String = format.format(MIDNIGHT + 1)

    private fun options() = fixedDateFormatOptions {
        addCustomScenario {
            parallel {
                thread { actor(FixedDateFormatInOrderTest::formatMidnight) }
                thread { actor(FixedDateFormatInOrderTest::formatMidnightPlusOne) }
            }
        }
    }

    @Test fun classic() { warmUpFixedDateFormat(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpFixedDateFormat(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpFixedDateFormat(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

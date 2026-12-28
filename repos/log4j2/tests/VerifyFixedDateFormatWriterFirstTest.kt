// Verifier's diagnostic for the false negative T1: the scenario of FindingFixedDateFormatMidnightTest with the two
// threads swapped, so that the thread that updates the cache (format(MIDNIGHT)) is Thread 1 and the reader of the
// old day (format(MIDNIGHT - 1)) is Thread 2. The event-structure checker schedules the threads in a fixed order;
// with the original order the reader runs first and only a backward revisit can let it see the update.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyFixedDateFormatWriterFirstTest {
    private val format = newFormatCachingDec8()

    @Operation fun formatMidnight(): String = format.format(MIDNIGHT)
    @Operation fun formatBeforeMidnight(): String = format.format(MIDNIGHT - 1)

    private fun options() = fixedDateFormatOptions {
        addCustomScenario {
            parallel {
                thread { actor(VerifyFixedDateFormatWriterFirstTest::formatMidnight) }
                thread { actor(VerifyFixedDateFormatWriterFirstTest::formatBeforeMidnight) }
            }
        }
    }

    @Test fun classic() { warmUpFixedDateFormat(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpFixedDateFormat(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpFixedDateFormat(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

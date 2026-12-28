// logback-core 1.6.8 — AppenderAttachableImpl / COWArrayList: an appender attached while another thread logs
// is skipped by every later event (until the next change of the list), although isAttached() reports it.
// The logging thread's refresh of the cached array (COWArrayList.refreshCopy) copies the list before the
// addition and marks the copy fresh after the addition has marked it stale.
import ch.qos.logback.core.spi.AppenderAttachableImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAppenderAddedDuringLoggingTest {
    private val appender = BitAppender("a0", 1)
    private val aai = AppenderAttachableImpl<BitEvent>()

    @Operation fun addAppender() = aai.addAppender(appender)
    @Operation fun isAttached(): Boolean = aai.isAttached(appender)
    /** The bits of the appenders that saw the event: 1 if the appender ran, 0 if not. */
    @Operation fun appendLoop(): Int {
        val event = BitEvent()
        aai.appendLoopOnAppenders(event)
        return event.seen
    }

    // An empty list; one thread logs while the other attaches an appender; then one more event is logged.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAppenderAddedDuringLoggingTest::appendLoop) }
                    thread { actor(FindingAppenderAddedDuringLoggingTest::addAppender) }
                }
                post {
                    actor(FindingAppenderAddedDuringLoggingTest::appendLoop)
                    actor(FindingAppenderAddedDuringLoggingTest::isAttached)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

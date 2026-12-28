// logback-classic 1.6.8 — ch.qos.logback.classic.Logger: the first addAppender() creates the logger's
// AppenderAttachableImpl and stores it in the plain field `aai` (Logger.java:222-226); callAppenders() reads that
// field without a lock (Logger.java:270-275). Does a logging thread that sees the new object see it fully built
// (AppenderAttachableImpl.appenderList is final, the fields of the COWArrayList behind it are not)?
// One custom scenario, no operation after the parallel part: both results of log() ("A" or null) are
// linearizable, so only an exception (a half-built object) can make it fail.
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Sets its name as the message of the events it receives (LoggingEvent.setMessage accepts one call per event). */
class MarkingAppender(name: String) : BareAppender<ILoggingEvent>(name) {
    override fun append(event: ILoggingEvent) { (event as LoggingEvent).message = getName() }
}

/** Does nothing. */
class SilentAppender(name: String) : BareAppender<ILoggingEvent>(name) {
    override fun append(event: ILoggingEvent) {}
}

class LoggerAppenderPublicationTest {
    private val ctx = LoggerContext()
    private val logger = ctx.getLogger("a")
    private val appender = MarkingAppender("A")

    init {
        // The root has an appender, so callAppenders() never takes the "no appender" warning path.
        ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(SilentAppender("R"))
    }

    @Operation fun addAppender() = logger.addAppender(appender)

    /** callAppenders() walks "a" and then the root: "A" if it saw the new appender, null if not. */
    @Operation fun log(): String? {
        val event = LoggingEvent()
        logger.callAppenders(event)
        return event.message
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(LoggerAppenderPublicationTest::addAppender) }
                    thread { actor(LoggerAppenderPublicationTest::log) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

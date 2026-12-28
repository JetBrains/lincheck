// logback-core 1.6.8 — ch.qos.logback.core.spi.AppenderAttachableImpl, the appender list of every Logger
// (a COWArrayList underneath). Two appenders; appendLoop() returns the bits of the appenders that saw its event.
// Checked for linearizability under sequential consistency and under the relaxed Java memory model.
import ch.qos.logback.core.spi.AppenderAttachableImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class AppenderAttachableImplTest {
    private val appenders = arrayOf(BitAppender("a0", 1), BitAppender("a1", 2))
    private val aai = AppenderAttachableImpl<BitEvent>()

    @Operation fun addAppender(@Param(name = "i") i: Int) = aai.addAppender(appenders[i])
    @Operation fun detachAppender(@Param(name = "i") i: Int): Boolean = aai.detachAppender(appenders[i])
    @Operation fun detachAppenderByName(@Param(name = "i") i: Int): Boolean = aai.detachAppender(appenders[i].getName())
    @Operation fun isAttached(@Param(name = "i") i: Int): Boolean = aai.isAttached(appenders[i])
    @Operation fun detachAndStopAllAppenders() = aai.detachAndStopAllAppenders()
    @Operation fun appendLoop(): Int {
        val event = BitEvent()
        aai.appendLoopOnAppenders(event)
        return event.seen
    }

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

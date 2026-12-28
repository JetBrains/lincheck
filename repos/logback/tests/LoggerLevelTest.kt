// logback-classic 1.6.8 — ch.qos.logback.classic.Logger / LoggerContext: effective-level propagation
// (setLevel on "a" and on the root) against child creation (getLogger("a.b.d")) and lock-free reads of the
// effective level (a plain int field). Reads target one logger each ("a.b.c", or "a.b.d" at its creation):
// propagation is not atomic across loggers by design, so a test that reads two loggers in one thread would fail
// under plain interleavings without a bug.
// Checked for linearizability under sequential consistency and under the relaxed Java memory model.
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private fun levelOf(i: Int): Level? = when (i) {
    1 -> Level.INFO
    2 -> Level.WARN
    else -> null
}

@Param(name = "level", gen = IntGen::class, conf = "0:2")
class LoggerLevelTest {
    private val ctx = LoggerContext()
    private val root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
    private val a = ctx.getLogger("a")
    private val abc = ctx.getLogger("a.b.c")

    @Operation fun setLevelA(@Param(name = "level") i: Int) = a.setLevel(levelOf(i))
    // The root level cannot be null: 0 stands for ERROR there.
    @Operation fun setLevelRoot(@Param(name = "level") i: Int) = root.setLevel(levelOf(i) ?: Level.ERROR)
    @Operation fun effectiveLevelABC(): String = abc.effectiveLevel.toString()
    @Operation fun getLoggerABD(): String = ctx.getLogger("a.b.d").effectiveLevel.toString()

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

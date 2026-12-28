// Verifier's probe of gkd's tool gap G2: under sc and jmm, FileLogWriterDrainTest fails with "Concurrent test has hung"
// and nothing else. In the lambda (general-purpose) form a TimeoutFailure (the 30 s invocation timeout,
// LincheckSettings.DEFAULT_INVOCATION_TIMEOUT_MS) is rendered by its title only (Reporter.kt:361-376): its thread dump
// is dropped, while a livelock or deadlock found by the strategy prints its trace and execution graph.
//
// The probe explores the agent's program "slots" (Support.kt) with the agent's settings (ignoringJdkIo().model(...))
// through the event-structure strategy directly, so that it can print, after every completed execution, the elapsed
// time and the exploration statistics (events per execution graph, inconsistent and restarted explorations), and,
// if an invocation times out, the thread dump that the report drops. The invocation timeout is lowered to 25 s so
// that the dump arrives within the run's time limit.
//
// Compiled with -Xfriend-paths=<lincheck jar> (like the kit's harness): it uses internal Lincheck classes.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.TimeoutFailure
import org.jetbrains.lincheck.createStrategy
import org.jetbrains.lincheck.datastructures.verifier.Verifier
import org.jetbrains.lincheck.instrumentationMode
import org.jetbrains.lincheck.jmmhunt.*
import org.jetbrains.lincheck.jvm.agent.LincheckInstrumentation
import org.jetbrains.lincheck.runner.LambdaRunner
import org.jetbrains.lincheck.scenario.ExecutionResult
import org.jetbrains.lincheck.scenario.ExecutionScenario
import org.jetbrains.lincheck.scenario.parallelResults
import org.jetbrains.lincheck.strategy.Strategy
import org.jetbrains.lincheck.strategy.runIteration
import org.jetbrains.lincheck.util.ExceptionResult
import org.jetbrains.lincheck.util.ValueResult
import org.jetbrains.lincheck.withLincheckTestContext
import org.junit.Test

class ToolGapDrainTimeoutTest {
    private fun probe(model: Model) {
        val path = logDirFor("probe-$model")
        warmUp(path)
        val settings = ignoringJdkIo().model(model).apply { invocationTimeoutMs = 25_000 }
        val block = { program(path, slotsLimits(), slotsFirst(), slotsSecond(), setOf("e1")) }
        val start = System.nanoTime()
        fun ms() = (System.nanoTime() - start) / 1_000_000
        var completed = 0
        // The strategy is held as a Strategy and its statistics are read reflectively: naming
        // EventStructureStrategy needs its supertype EventTracker (bootstrap.jar), which is not on the test classpath.
        lateinit var strategy: Strategy
        fun stats(): Any = strategy.javaClass.getMethod("getStats").invoke(strategy)
        fun stat(name: String): Any? = stats().let { it.javaClass.getMethod(name).invoke(it) }
        fun progress(): String =
            "total=${stat("getTotalInvocations")} consistent=${stat("getConsistentInvocations")} " +
                "inconsistent=${stat("getInconsistentInvocations")} blocked=${stat("getBlockedInvocations")} " +
                "restarted=${stat("getRestartedExplorations")} maxEvents=${stat("getMaxExecutionEvents")} " +
                "avgEvents=${"%.0f".format(stat("getAverageExecutionEvents") as Double)}"
        val verifier = object : Verifier {
            override fun verifyResults(scenario: ExecutionScenario?, results: ExecutionResult?): Boolean {
                val outcome = when (val r = results!!.parallelResults[0][0]) {
                    is ValueResult -> (r.value as Run).let { "dropped=${it.dropped} problems=${it.problems}" }
                    is ExceptionResult -> "exception ${r.throwable}"
                    else -> "$r"
                }
                completed++
                println("[+${ms()} ms] completed #$completed: $outcome | ${progress()}")
                return true
            }
        }
        withLincheckTestContext(settings.instrumentationMode) {
            LincheckInstrumentation.ensureObjectIsTransformed(block)
            strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
            check(strategy.javaClass.simpleName == "EventStructureStrategy") { "strategy: ${strategy.javaClass}" }
            strategy.use {
                val failure = strategy.runIteration(30, verifier)
                println("[+${ms()} ms] end of exploration: failure=${failure?.javaClass?.simpleName} | ${progress()}")
                println(stats())
                if (failure is TimeoutFailure) {
                    println("== thread dump of the timed-out invocation (dropped by the report):")
                    for ((t, frames) in failure.threadDump) {
                        println("Thread ${t.name} (${t.state}):")
                        frames.take(40).forEach { println("\tat $it") }
                    }
                } else if (failure != null) {
                    println(failure.toString().lines().take(60).joinToString("\n"))
                }
            }
        }
    }

    @Test fun sc() = probe(Model.SC)
    @Test fun jmm() = probe(Model.JMM)

    /** One JVM for two checks (the verifier's call budget): the re-check of G1 first, then the jmm probe. */
    @Test fun timedWaitThenJmm() {
        ToolGapTimedWaitMonitorTest().all()
        probe(Model.JMM)
    }
}

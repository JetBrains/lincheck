// A variant of the harness's explore (harness/src/JmmHunt.kt:104-150) that first runs [prime] invocations of the block
// with a throw-away strategy inside the same instrumentation install, then explores with a fresh strategy.
// Purpose: the experimental strategy restarts its exploration when classes are instrumented lazily during an
// invocation (lincheck EventStructureStrategy.kt:163-174), and in RootServiceLifecycleTest and
// ToolGapCoroutineLaunchReplayTest the replay right after that restart diverges. Every harness explore() call is a new
// install, so only priming inside the same install keeps the restart out of the exploration that counts.
// Uses the same internal Lincheck classes as the harness (compiled with -Xfriend-paths=<lincheck jar>).
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.createStrategy
import org.jetbrains.lincheck.datastructures.verifier.Verifier
import org.jetbrains.lincheck.instrumentationMode
import org.jetbrains.lincheck.jmmhunt.Exploration
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.model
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

/** [invocationTimeoutMs]: Lincheck's default is 30 s; a diverging replay is reported only after it ("has hung"). */
fun <T> explorePrimed(
    model: Model, prime: Int, invocations: Int, invocationTimeoutMs: Long = 30_000, block: () -> T,
): Exploration<T> {
    val settings = LincheckSettings().model(model).apply { this.invocationTimeoutMs = invocationTimeoutMs }
    val values = mutableListOf<T>()
    val exceptions = mutableListOf<Throwable>()
    val acceptAll = object : Verifier {
        override fun verifyResults(scenario: ExecutionScenario?, results: ExecutionResult?): Boolean = true
    }
    val verifier = object : Verifier {
        override fun verifyResults(scenario: ExecutionScenario?, results: ExecutionResult?): Boolean {
            when (val result = results!!.parallelResults[0][0]) {
                is ExceptionResult -> {
                    exceptions += result.throwable
                    return false
                }
                is ValueResult -> {
                    @Suppress("UNCHECKED_CAST")
                    values += result.value as T
                }
                else -> error("Unexpected result: $result")
            }
            return true
        }
    }
    var failure: String? = null
    var exhausted = false
    var stats = ""
    withLincheckTestContext(settings.instrumentationMode) {
        LincheckInstrumentation.ensureObjectIsTransformed(block)
        // Typed as Strategy: EventStructureStrategy's supertypes live in the agent's bootstrap jar, which is not on the
        // tests' compile classpath; its statistics are read reflectively.
        val primer: Strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
        primer.use {
            val primeFailure = primer.runIteration(prime, acceptAll)
            println("  priming in the same install: $prime invocation(s), failure=${primeFailure != null}")
            println("  priming stats: ${statsOf(primer).replace("\n", " ").replace(Regex(" +"), " ")}")
        }
        val strategy: Strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
        strategy.use {
            val lincheckFailure = strategy.runIteration(invocations, verifier)
            failure = lincheckFailure?.toString()
            exhausted = lincheckFailure == null && !strategy.nextInvocation()
            stats = statsOf(strategy)
        }
    }
    return Exploration(values, exceptions, failure, exhausted, stats)
}

private fun statsOf(strategy: Strategy): String = strategy.javaClass.getMethod("getStats").invoke(strategy).toString()

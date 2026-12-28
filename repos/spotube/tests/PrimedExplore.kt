// A variant of the harness's explore (harness/src/JmmHunt.kt:104-150), for programs that touch many library classes
// (kotlinx.coroutines, kotlinx.serialization, Ktor's URL parser, DataStore): the checker instruments each class
// when an execution first uses it, which took longer than the invocation timeout in the first execution
// (out/logs/run2-mock-client/GitHubClientRateLimitLoadTest.jmm.log: "Concurrent test has hung" after one execution).
// Here one priming invocation runs first, with its own strategy but inside the same instrumentation install, and
// with a long invocation timeout; then a fresh strategy explores until it is exhausted, reaches [invocations],
// finds a failure, or the time budget runs out (the verifier then stops the exploration; that stop is not a failure).
// The same approach as repos/v2rayng/tests/PrimedExplore.kt; compiled with -Xfriend-paths=<lincheck jar>.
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

fun <T> explorePrimed(
    name: String, model: Model, invocations: Int, budget: HuntBudget, invocationTimeoutMs: Long = 100_000,
    block: () -> T,
): Exploration<T> {
    val settings = LincheckSettings().model(model).apply { this.invocationTimeoutMs = invocationTimeoutMs }
    val values = mutableListOf<T>()
    val exceptions = mutableListOf<Throwable>()
    var outOfTime = false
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
            if (budget.remaining() <= 0) {
                outOfTime = true
                return false
            }
            return true
        }
    }
    var failure: String? = null
    var exhausted = false
    var stats = ""
    withLincheckTestContext(settings.instrumentationMode) {
        LincheckInstrumentation.ensureObjectIsTransformed(block)
        val t0 = System.currentTimeMillis()
        // Typed as Strategy: EventStructureStrategy's supertypes live in the agent's bootstrap jar.
        val primer: Strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
        primer.use {
            val primeFailure = primer.runIteration(1, acceptAll)
            println("HUNT_PRIME $name [$model]: 1 invocation in ${System.currentTimeMillis() - t0} ms, " +
                "failure=${primeFailure?.toString()?.lineSequence()?.firstOrNull()}")
        }
        val strategy: Strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
        strategy.use {
            val lincheckFailure = strategy.runIteration(invocations, verifier)
            if (lincheckFailure != null && !(outOfTime && exceptions.isEmpty())) failure = lincheckFailure.toString()
            exhausted = lincheckFailure == null && !strategy.nextInvocation()
            stats = strategy.javaClass.getMethod("getStats").invoke(strategy).toString()
        }
    }
    val e = Exploration(values, exceptions, failure, exhausted, stats)
    println("HUNT_LITMUS $name [$model] cap=$invocations exhausted=$exhausted outOfTime=$outOfTime " +
        "completed=${values.size + exceptions.size}")
    print(e)
    println("stats=$stats")
    return e
}

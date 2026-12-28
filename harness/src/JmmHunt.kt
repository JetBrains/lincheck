/*
 * Helpers for hunting relaxed-memory bugs with Lincheck's experimental (event-structure) model checker.
 *
 * The tests configure Lincheck with the public `LincheckSettings` API and run the classic model checker through
 * `Lincheck.runConcurrentTest`; the functions declared here select the experimental checker and its memory model.
 * [explore] needs internal Lincheck classes (the lambda runner and the strategy factory),
 * so this file is compiled with `-Xfriend-paths=<lincheck jar>`.
 */
package org.jetbrains.lincheck.jmmhunt

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.LincheckSettings.MemoryModel
import org.jetbrains.lincheck.LincheckSettings.TestingStrategy.ModelChecking.Algorithm
import org.jetbrains.lincheck.createStrategy
import org.jetbrains.lincheck.datastructures.verifier.Verifier
import org.jetbrains.lincheck.instrumentationMode
import org.jetbrains.lincheck.jvm.agent.LincheckInstrumentation
import org.jetbrains.lincheck.runner.LambdaRunner
import org.jetbrains.lincheck.scenario.ExecutionResult
import org.jetbrains.lincheck.scenario.ExecutionScenario
import org.jetbrains.lincheck.scenario.parallelResults
import org.jetbrains.lincheck.strategy.managed.eventstructure.EventStructureStrategy
import org.jetbrains.lincheck.strategy.runIteration
import org.jetbrains.lincheck.util.ExceptionResult
import org.jetbrains.lincheck.util.ValueResult
import org.jetbrains.lincheck.withLincheckTestContext

/** Memory model the experimental model checker explores executions under. */
enum class Model(val memoryModel: MemoryModel) {
    /** Sequential consistency: every execution is an interleaving of the threads' steps. */
    SC(MemoryModel.SequentialConsistency),

    /** The relaxed Java memory model with access modes: plain, opaque, release/acquire, volatile, final. */
    JMM(MemoryModel.RelaxedJava),
}

/**
 * Returns a copy of these settings that runs the experimental (event-structure) model checker under [model];
 * failures carry the execution graph. The other model-checking and scenario settings are kept.
 */
fun LincheckSettings.model(model: Model): LincheckSettings = copy().apply {
    modelChecking {
        algorithm = Algorithm.EventStructure
        memoryModel = model.memoryModel
        printExecutionGraph = true
    }
}

/** Runs the Lincheck test declared by [testClass] and returns the rendered failure, or `null` if none was found. */
fun LincheckSettings.failureOrNull(testClass: Class<*>): String? =
    try {
        Lincheck.runConcurrentTest(this, testClass)
        null
    } catch (e: LincheckAssertionError) {
        e.failure.toString()
    }

/**
 * Runs the Lincheck test declared by [testClass]; on a failure prints the report
 * (scenario, results and the execution graph of the failing execution) and throws.
 */
fun LincheckSettings.checkOrFail(testClass: Class<*>) {
    val failure = failureOrNull(testClass) ?: return
    println(failure)
    throw AssertionError("Lincheck found a failure, see the report above")
}

/** Result of [explore]: what the block returned or threw in every explored execution. */
class Exploration<T>(
    /** Values returned by the block, one per completed consistent execution. */
    val values: List<T>,
    /** Exceptions thrown by the block, one per completed consistent execution that threw. */
    val exceptions: List<Throwable>,
    /** Deadlock, livelock, timeout or internal failure reported by the model checker, rendered with its execution graph. */
    val failure: String?,
    /** Whether the whole execution space was explored within the invocation budget. */
    val exhausted: Boolean,
    /** Exploration statistics of the event-structure strategy. */
    val stats: String,
) {
    val distinctValues: Set<T> get() = values.toSet()

    override fun toString(): String = buildString {
        appendLine("exhausted=$exhausted completed=${values.size + exceptions.size}")
        appendLine("values=${values.groupingBy { it }.eachCount()}")
        appendLine("exceptions=${exceptions.groupingBy { it.toString() }.eachCount()}")
        if (failure != null) appendLine("failure:\n$failure")
    }
}

/**
 * Explores the executions of [block] under [model] and collects the outcome of every consistent one.
 *
 * The block is a litmus-style program: it creates the object under test, starts threads, joins them,
 * and returns whatever the test wants to assert on.
 * Unlike the lambda form of `Lincheck.runConcurrentTest`, which stops at the first exception,
 * this collects the results of all explored executions.
 *
 * @param invocations upper bound on the number of explored executions.
 * @param stopOnException stop at the first execution in which the block throws, keeping its execution graph.
 */
fun <T> explore(
    model: Model,
    invocations: Int = 20_000,
    stopOnException: Boolean = false,
    block: () -> T,
): Exploration<T> {
    val settings = LincheckSettings().model(model)
    val values = mutableListOf<T>()
    val exceptions = mutableListOf<Throwable>()
    val verifier = object : Verifier {
        override fun verifyResults(scenario: ExecutionScenario?, results: ExecutionResult?): Boolean {
            when (val result = results!!.parallelResults[0][0]) {
                is ExceptionResult -> {
                    exceptions += result.throwable
                    return !stopOnException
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
        val strategy = settings.createStrategy(LambdaRunner.fromFunction(settings.invocationTimeoutMs, block))
            as EventStructureStrategy
        strategy.use {
            val lincheckFailure = strategy.runIteration(invocations, verifier)
            failure = lincheckFailure?.toString()
            exhausted = lincheckFailure == null && !strategy.nextInvocation()
            stats = strategy.stats.toString()
        }
    }
    return Exploration(values, exceptions, failure, exhausted, stats)
}

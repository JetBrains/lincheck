package org.jetbrains.kotlinx.lincheck_test.strategy.eventstructure

import org.jetbrains.kotlinx.lincheck.execution.*
import org.jetbrains.kotlinx.lincheck.strategy.runIteration
import org.jetbrains.kotlinx.lincheck.strategy.managed.eventstructure.consistency.MemoryModel
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.jvm.agent.InstrumentationMode
import org.jetbrains.lincheck.jvm.agent.LincheckInstrumentation.ensureObjectIsTransformed
import org.jetbrains.lincheck.withLincheckTestContext
import org.junit.Assert

internal fun <Outcome> thesisBenchmark(
    testClass: Class<*>,
    testScenario: ExecutionScenario,
    outcomeVerifier: OutcomeVerifier<Outcome>,
    memoryModel: MemoryModel,
    invocations: Int,
    getOutcome: (ExecutionResult) -> Outcome,
) {
    val budget = Integer.getInteger("eval.invocations", invocations)
    val outcomes = mutableListOf<Outcome>()
    val verifier = getResultsVerifier { result ->
        outcomes.add(getOutcome(result))
        if (outcomes.size % 10000 == 0) println("EVAL_PROGRESS completed=${outcomes.size}")
        true
    }
    withLincheckTestContext(InstrumentationMode.EXPERIMENTAL_MODEL_CHECKING) {
        createStrategy(testClass, memoryModel, testScenario).use { strategy ->
            val start = System.nanoTime()
            val failure = strategy.runIteration(budget, verifier)
            val seconds = (System.nanoTime() - start) / 1e9
            val exhausted = failure == null && !strategy.nextInvocation()
            println("EVAL_BUDGET invocations=$budget")
            println("EVAL_RESULT outcomes=${outcomes.size} exhausted=$exhausted seconds=$seconds failure=${failure?.javaClass?.simpleName}")
            println("Stats: ${strategy.stats}")
            Assert.assertNull("Exploration failed: $failure", failure)
            Assert.assertTrue("Exploration budget exhausted", exhausted)
            outcomeVerifier.verify(outcomes)
        }
    }
}

internal inline fun <reified Outcome> thesisBenchmark(
    outcomeVerifier: OutcomeVerifier<Outcome>,
    memoryModel: MemoryModel,
    invocations: Int,
    noinline block: () -> Outcome,
) {
    val testCfg = ModelCheckingOptions().analyzeStdLib(true).createTestConfigurations(block::class.java)
    val budget = Integer.getInteger("eval.invocations", invocations)
    val outcomes = mutableListOf<Outcome>()
    val verifier = getResultsVerifier { result ->
        outcomes.add(getValue<Outcome>(result.parallelResults[0][0]!!))
        if (outcomes.size % 10000 == 0) println("EVAL_PROGRESS completed=${outcomes.size}")
        true
    }
    withLincheckTestContext(InstrumentationMode.EXPERIMENTAL_MODEL_CHECKING) {
        ensureObjectIsTransformed(block)
        createStrategy(testCfg.timeoutMs, testCfg.createSettings(), testCfg.inIdeaPluginReplayMode, memoryModel, block).use { strategy ->
            val start = System.nanoTime()
            val failure = strategy.runIteration(budget, verifier)
            val seconds = (System.nanoTime() - start) / 1e9
            val exhausted = failure == null && !strategy.nextInvocation()
            println("EVAL_BUDGET invocations=$budget")
            println("EVAL_RESULT outcomes=${outcomes.size} exhausted=$exhausted seconds=$seconds failure=${failure?.javaClass?.simpleName}")
            println("Stats: ${strategy.stats}")
            Assert.assertNull("Exploration failed: $failure", failure)
            Assert.assertTrue("Exploration budget exhausted", exhausted)
            outcomeVerifier.verify(outcomes)
        }
    }
}

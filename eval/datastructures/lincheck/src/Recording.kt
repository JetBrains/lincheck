package org.jetbrains.lincheck_test.datastructures.eventstructure

import org.jetbrains.kotlinx.lincheck.checkImpl
import org.jetbrains.kotlinx.lincheck_test.util.checkFailureIsNotLincheckInternalBug
import org.jetbrains.lincheck.datastructures.ManagedCTestConfiguration
import org.jetbrains.lincheck.datastructures.ModelCheckingCTestConfiguration
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Options

/** Records returned checker failures without treating arbitrary AssertionErrors as benchmark success. */
internal fun <O : Options<O, *>> O.recordCheck(testClass: Class<*>) {
    // Overrides the test class's per-scenario invocation budget, for budget-search experiments.
    System.getProperty("eval.invocations")?.toInt()?.let {
        invocationsPerIteration(it)
    }
    if (this is ModelCheckingOptions) {
        System.getProperty("eval.loopSwitch")?.toInt()?.let {
            loopIterationsBeforeThreadSwitch(it)
        }
        // Raised for the SingleWriterHashTable supplement, whose resize loop exceeds the default bound of 50.
        System.getProperty("eval.loopBound")?.toInt()?.let {
            loopBound(it)
        }
    }
    val cfg = createTestConfigurations(testClass)
    val model = (cfg as? ModelCheckingCTestConfiguration)?.memoryModel
    val managed = cfg as? ManagedCTestConfiguration
    println("EVAL_CONFIG class=${testClass.simpleName}" +
        " iterations=${cfg.iterations} invocations=${cfg.invocationsPerIteration}" +
        " threads=${cfg.threads} actorsPerThread=${cfg.actorsPerThread}" +
        " actorsBefore=${cfg.actorsBefore} actorsAfter=${cfg.actorsAfter}" +
        " minimize=${cfg.minimizeFailedScenario} customScenarios=${cfg.customScenarios.size}" +
        " model=$model obstructionFreedom=${managed?.checkObstructionFreedom}" +
        " loopBound=${managed?.loopBound} loopSwitch=${managed?.loopIterationsBeforeThreadSwitch}" +
        " recursionBound=${managed?.recursionBound} stdLib=${managed?.stdLibAnalysisEnabled}" +
        " awaitLoops=${managed?.awaitLoopsAnalysisEnabled}" +
        " invocationTimeoutMs=${cfg.timeoutMs}")
    val start = System.nanoTime()
    val failure = checkImpl(testClass)
    val elapsed = (System.nanoTime() - start) / 1e9
    if (failure != null) {
        checkFailureIsNotLincheckInternalBug(failure)
        println("EVAL_FAILURE_BEGIN")
        println(failure)
        println("EVAL_FAILURE_END")
    }
    println("EVAL_RESULT status=${failure?.javaClass?.simpleName ?: "NO_FAILURE"} checkSeconds=$elapsed")
}

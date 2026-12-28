// Verifier's re-run of LambdaConcurrencyLimiterTest (unchanged operations and scenarios) with the classic checker's
// forced thread switch moved from every 10th to every 100th loop iteration (GUIDE-RUN3 §6, open part of L24 (b)):
// regionOf() (LambdaConcurrencyLimiter.java:307-326) scans about 25 characters of the ARN in every operation, so
// with the default setting a thread is forced off the CPU inside it and some interleavings are never explored
// (the 93 "Cannot reproduce the interleaving" warnings of the original classic run).
package io.floci.aws.services.lambda

import io.floci.aws.core.common.AwsException
import io.floci.aws.services.lambda.model.LambdaFunction
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "n", gen = IntGen::class, conf = "1:2")
class VerifyLambdaConcurrencyLimiterLoopTest {
    // A region of 3 concurrent executions that keeps at least 1 unreserved.
    private val limiter = LambdaConcurrencyLimiter(3, 1)
    private val unreserved = function("unreserved", null)
    private val reserved = function("reserved", 1)

    init {
        limiter.setReserved(reserved.functionArn, 1)
    }

    /** An invocation of a function without reserved concurrency; the permit is kept. False when throttled. */
    @Operation
    fun invokeUnreserved(): Boolean = invoke(unreserved)

    /** An invocation of the function with reserved concurrency 1; the permit is kept. False when throttled. */
    @Operation
    fun invokeReserved(): Boolean = invoke(reserved)

    /** PutFunctionConcurrency for a third function; false on LimitExceededException. */
    @Operation
    fun reserveOther(@Param(name = "n") n: Int): Boolean =
        try {
            limiter.validateAndSetReserved(OTHER_ARN, n)
            true
        } catch (e: AwsException) {
            false
        }

    /** DeleteFunctionConcurrency for the third function: the previous value, or 0. */
    @Operation
    fun clearOther(): Int = limiter.clearReserved(OTHER_ARN) ?: 0

    private fun invoke(fn: LambdaFunction): Boolean =
        try {
            limiter.acquire(fn)
            true
        } catch (e: AwsException) {
            false
        }

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
            // The unreserved pool (3 - 1 reserved = 2) shrinks to 1 while two invocations claim it.
            addCustomScenario {
                parallel {
                    thread {
                        actor(VerifyLambdaConcurrencyLimiterLoopTest::invokeUnreserved)
                        actor(VerifyLambdaConcurrencyLimiterLoopTest::invokeUnreserved)
                    }
                    thread {
                        actor(VerifyLambdaConcurrencyLimiterLoopTest::reserveOther, 1)
                        actor(VerifyLambdaConcurrencyLimiterLoopTest::invokeReserved)
                    }
                }
                post {
                    actor(VerifyLambdaConcurrencyLimiterLoopTest::invokeUnreserved)
                    actor(VerifyLambdaConcurrencyLimiterLoopTest::invokeReserved)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val OTHER_ARN = "arn:aws:lambda:us-east-1:000000000000:function:other"

        fun function(name: String, reservedConcurrency: Int?): LambdaFunction {
            val fn = LambdaFunction()
            fn.functionArn = "arn:aws:lambda:us-east-1:000000000000:function:" + name
            fn.reservedConcurrentExecutions = reservedConcurrency
            return fn
        }

        init {
            // Class initialisation (the logger, the static set of malformed ARNs, the model) outside the executions.
            val warm = LambdaConcurrencyLimiter(3, 1)
            warm.acquire(function("warm-up", null)).close()
            warm.validateAndSetReserved(OTHER_ARN, 1)
            try {
                warm.validateAndSetReserved(OTHER_ARN, 3)
            } catch (e: AwsException) {
                // the exhausted-pool path, with its log line
            }
        }
    }
}

// Verifier's test for F2, second shape (httpcore5 5.5, ComplexFuture): the dependency is set before; cancel()
// races with completed(). cancel() wins BasicFuture's lock (ComplexFuture.java:86), completed() loses (72) but still
// clears the dependency (73), and cancel() then takes null (87). The future is cancelled, the dependency is not.
// Only that outcome is flagged: the post operation is false in every sequential order and in the (not claimed)
// outcome where completed() wins and the losing cancel() still cancels the dependency.
import org.apache.hc.core5.concurrent.BasicFuture
import org.apache.hc.core5.concurrent.Cancellable
import org.apache.hc.core5.concurrent.ComplexFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyComplexFutureCancelVsCompletedTest {
    private val future = ComplexFuture<Int>(null)
    private val dependency = BasicFuture<Int>(null)

    @Operation fun setDependency() = future.setDependency(dependency as Cancellable)
    @Operation fun cancel() { future.cancel() }
    @Operation fun complete() { future.completed(2) }

    /** ComplexFuture.java:36-37: "Dependent process will get cancelled if the future itself is cancelled." */
    @Operation fun cancelledButDependencyAlive(): Boolean = future.isCancelled && !dependency.isCancelled

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(VerifyComplexFutureCancelVsCompletedTest::setDependency) }
                parallel {
                    thread { actor(VerifyComplexFutureCancelVsCompletedTest::cancel) }
                    thread { actor(VerifyComplexFutureCancelVsCompletedTest::complete) }
                }
                post { actor(VerifyComplexFutureCancelVsCompletedTest::cancelledButDependencyAlive) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = VerifyComplexFutureCancelVsCompletedTest()
            warmUp.setDependency(); warmUp.cancel(); warmUp.complete(); warmUp.cancelledButDependencyAlive()
        }
    }
}

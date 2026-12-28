// httpcore5 5.5 — ComplexFuture: a cancel() that runs while setDependency(d) is between its isDone() check and its
// dependencyRef.set(d) does not cancel d, and d stays registered on the cancelled future.
// ComplexFuture.java:54-57 checks and then sets; cancel() (ComplexFuture.java:86-89) takes the dependency
// with getAndSet(null) in between and finds none.
import org.apache.hc.core5.concurrent.BasicFuture
import org.apache.hc.core5.concurrent.Cancellable
import org.apache.hc.core5.concurrent.ComplexFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingComplexFutureLostCancelTest {
    private val future = ComplexFuture<Int>(null)
    private val dependency = BasicFuture<Int>(null)

    @Operation fun setDependency() = future.setDependency(dependency as Cancellable)
    @Operation fun cancel(): Boolean = future.cancel()
    @Operation fun dependencyCancelled(): Boolean = dependency.isCancelled

    // In either order the dependency ends up cancelled: by cancel() (set first) or by setDependency() (cancel first).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingComplexFutureLostCancelTest::setDependency) }
                    thread { actor(FindingComplexFutureLostCancelTest::cancel) }
                }
                post { actor(FindingComplexFutureLostCancelTest::dependencyCancelled) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = FindingComplexFutureLostCancelTest()
            warmUp.setDependency(); warmUp.cancel(); warmUp.setDependency(); warmUp.dependencyCancelled()
        }
    }
}

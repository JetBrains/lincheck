// httpcore5 5.5 — org.apache.hc.core5.concurrent.ComplexFuture: "Dependent process will get cancelled if the
// future itself is cancelled." Races of setDependency with cancel and with completed.
import org.apache.hc.core5.concurrent.BasicFuture
import org.apache.hc.core5.concurrent.Cancellable
import org.apache.hc.core5.concurrent.ComplexFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * A ComplexFuture with one dependency (a BasicFuture standing for the lease or connect request it waits for).
 * The state of the dependency is inspected only after the parallel part: while `cancel` runs, the future is
 * already cancelled but the dependency not yet, which is how the class is written and not checked here.
 */
class ComplexFutureTest {
    private val future = ComplexFuture<Int>(null)
    private val dependency = BasicFuture<Int>(null)

    @Operation fun setDependency() = future.setDependency(dependency as Cancellable)
    @Operation fun cancel(): Boolean = future.cancel()
    @Operation fun complete(): Boolean = future.completed(2)
    @Operation fun isDone(): Boolean = future.isDone
    @Operation fun dependencyCancelled(): Boolean = dependency.isCancelled

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // setDependency against completed: both orders are legal (completed first: the dependency is cancelled).
            addCustomScenario {
                parallel {
                    thread { actor(ComplexFutureTest::setDependency) }
                    thread { actor(ComplexFutureTest::complete) }
                }
                post { actor(ComplexFutureTest::dependencyCancelled); actor(ComplexFutureTest::isDone) }
            }
            // cancel against completed with the dependency already set.
            addCustomScenario {
                initial { actor(ComplexFutureTest::setDependency) }
                parallel {
                    thread { actor(ComplexFutureTest::cancel) }
                    thread { actor(ComplexFutureTest::complete) }
                }
                post { actor(ComplexFutureTest::dependencyCancelled) }
            }
            // setDependency against cancel: in either order the dependency must end up cancelled.
            addCustomScenario {
                parallel {
                    thread { actor(ComplexFutureTest::setDependency) }
                    thread { actor(ComplexFutureTest::cancel) }
                }
                post { actor(ComplexFutureTest::dependencyCancelled) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = ComplexFutureTest()
            warmUp.setDependency(); warmUp.isDone(); warmUp.cancel(); warmUp.complete(); warmUp.setDependency()
            warmUp.dependencyCancelled()
        }
    }
}

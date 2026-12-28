// httpcore5 5.5 — BasicFuture.cancel() makes the future done before it marks it cancelled
// (BasicFuture.java:184-185, two volatile writes under the lock), while isDone() and isCancelled() read the flags
// without the lock: a reader can see a done future that is not cancelled, and then see it cancelled.
import org.apache.hc.core5.concurrent.BasicFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBasicFutureDoneNotCancelledTest {
    private val f = BasicFuture<Int>(null)

    @Operation fun cancel(): Boolean = f.cancel()
    @Operation fun isDone(): Boolean = f.isDone
    @Operation fun isCancelled(): Boolean = f.isCancelled

    // cancel() is the only way this future can complete, so a done future must be a cancelled one.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBasicFutureDoneNotCancelledTest::cancel) }
                    thread {
                        actor(FindingBasicFutureDoneNotCancelledTest::isDone)
                        actor(FindingBasicFutureDoneNotCancelledTest::isCancelled)
                    }
                }
                post { actor(FindingBasicFutureDoneNotCancelledTest::isCancelled) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = FindingBasicFutureDoneNotCancelledTest()
            warmUp.isDone(); warmUp.cancel(); warmUp.isCancelled()
        }
    }
}

// Vavr 1.1.0 — FutureImpl.cancel(false) sets the volatile `cancelled` flag (FutureImpl.java:282) before
// tryComplete publishes the CancellationException failure in `value` (line 399). A reader between the two
// writes sees a future that is cancelled but not completed; the Future Javadoc counts cancellation as one
// way of being completed.
import io.vavr.concurrent.Future
import io.vavr.concurrent.Promise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingFutureCancelTest {
    private val future: Future<Int> = Promise.make<Int>(DirectExecutor()).future()

    @Operation fun cancel(): Boolean = future.cancel(false)
    @Operation fun isCancelled(): Boolean = future.isCancelled()
    @Operation fun isCompleted(): Boolean = future.isCompleted()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingFutureCancelTest::cancel) }
                    thread { actor(FindingFutureCancelTest::isCancelled); actor(FindingFutureCancelTest::isCompleted) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

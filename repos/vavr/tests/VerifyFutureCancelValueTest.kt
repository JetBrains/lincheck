// Verifier's companion to FindingFutureCancelTest: what a caller sees when it acts on isCancelled().
// cancel's Javadoc (Future.java:667) says the result of a cancelled future "becomes a Failure(CancellationException)",
// so a caller that saw isCancelled() == true may read getValue().get(); inside the window between
// FutureImpl.java:282 and :399 getValue() is still None and Option.get() throws NoSuchElementException.
import io.vavr.concurrent.Future
import io.vavr.concurrent.Promise
import java.util.concurrent.CancellationException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyFutureCancelValueTest {
    private val future: Future<Int> = Promise.make<Int>(DirectExecutor()).future()

    @Operation fun cancel(): Boolean = future.cancel(false)

    @Operation fun cancelledResult(): String =
        if (future.isCancelled()) {
            val cause = future.getValue().get().getCause()
            if (cause is CancellationException) "Failure(CancellationException)" else "other failure"
        } else {
            "not cancelled"
        }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyFutureCancelValueTest::cancel) }
                    thread { actor(VerifyFutureCancelValueTest::cancelledResult) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

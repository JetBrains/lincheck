// Mutiny 3.3.2 — StrictMultiSubscriber: an invalid request racing with the upstream's completion makes the
// downstream receive HalfSerializer's internal completion placeholder as a failure.
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.StrictMultiSubscriber
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStrictMultiSubscriberPlaceholderTest {
    private val downstream = Recorder()
    private val strict = StrictMultiSubscriber<Int>(downstream).also { it.onSubscribe(NoopSubscription()) }

    // The upstream signals completion; the downstream calls request on the subscription it received.
    @Operation(nonParallelGroup = "upstream") fun onCompletion() = strict.onCompletion()
    @Operation(nonParallelGroup = "downstream") fun request(n: Int) = strict.request(n.toLong())
    @Operation fun events(): String = downstream.log()

    // Rule 3.9 in the class Javadoc: "negative requests should emit an onError(IllegalArgumentException)".
    // Allowed logs: "complete" (completion first, the late invalid request is ignored) or "error(IAE)".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStrictMultiSubscriberPlaceholderTest::onCompletion) }
                    thread { actor(FindingStrictMultiSubscriberPlaceholderTest::request, -1) }
                }
                post { actor(FindingStrictMultiSubscriberPlaceholderTest::events) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { MutinyWarmUp.ensure() }
    }
}

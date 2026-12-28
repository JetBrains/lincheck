// Verifier's test (Mutiny 3.3.2, F2): isolates the worst outcome of an invalid request racing with the upstream's
// completion in StrictMultiSubscriber: the downstream's only signal is HalfSerializer's bare completion placeholder,
// so the IllegalArgumentException is lost and the completion is turned into an unrelated failure.
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.StrictMultiSubscriber
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyStrictMultiSubscriberBarePlaceholderTest {
    private val downstream = Recorder()
    private val strict = StrictMultiSubscriber<Int>(downstream).also { it.onSubscribe(NoopSubscription()) }

    @Operation(nonParallelGroup = "upstream") fun onCompletion() = strict.onCompletion()
    @Operation(nonParallelGroup = "downstream") fun request(n: Int) = strict.request(n.toLong())

    // "error(placeholder)" only when the downstream's whole log is the bare placeholder; every other log
    // (sequentially "complete" or "error(IAE)"; the composite outcome of F2 too) maps to "other".
    @Operation fun outcome(): String = downstream.log().let { if (it == "error(placeholder)") it else "other" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyStrictMultiSubscriberBarePlaceholderTest::onCompletion) }
                    thread { actor(VerifyStrictMultiSubscriberBarePlaceholderTest::request, -1) }
                }
                post { actor(VerifyStrictMultiSubscriberBarePlaceholderTest::outcome) }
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

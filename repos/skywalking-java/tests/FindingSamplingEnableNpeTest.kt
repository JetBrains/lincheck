// SkyWalking Java agent 9.6.0 — sampling.SamplingService: the dynamic configuration switches sampling on
// (agent.sample_n_per_3_secs from the default -1 to 2) while an application thread starts a trace.
// handleSamplingRateChanged() sets `on = true` before it creates the counter, and trySampling() uses the counter
// as soon as it sees `on`.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSamplingEnableNpeTest {
    private val sampler = Sampler()

    /** Called by the single ConfigurationDiscoveryService thread. */
    @Operation(nonParallelGroup = "config") fun setRate(n: Int) = sampler.setRate(n)

    /** Called by every application thread that creates a tracing context (ContextManagerExtendService:95). */
    @Operation fun trySampling(): Boolean = sampler.service.trySampling("op")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSamplingEnableNpeTest::setRate, 2) }
                    thread { actor(FindingSamplingEnableNpeTest::trySampling) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

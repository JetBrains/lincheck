// SkyWalking Java agent 9.6.0 — sampling.SamplingService with agent.sample_n_per_3_secs = 2, a fresh 3-second window:
// two application threads start a trace at the same time. trySampling() makes one compareAndSet attempt and
// returns its result, so the thread that loses the race is told "do not sample" although the limit is not reached.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSamplingCasRaceTest {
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
                initial { actor(FindingSamplingCasRaceTest::setRate, 2) }
                parallel {
                    thread { actor(FindingSamplingCasRaceTest::trySampling) }
                    thread { actor(FindingSamplingCasRaceTest::trySampling) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

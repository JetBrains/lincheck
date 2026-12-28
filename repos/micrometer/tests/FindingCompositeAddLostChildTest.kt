// Micrometer 1.18.0 — CompositeMeterRegistry.add(registry) that runs while another thread registers a meter with
// the composite: the new registry never gets that meter, and the meter's increments never reach it.
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCompositeAddLostChildTest {
    companion object { init { MicrometerWarmUp.ensure() } }

    private val clock = ManualClock()
    private val r1 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val r2 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val composite = CompositeMeterRegistry(clock).add(r1)

    @Operation fun inc() { composite.counter("c").increment() }
    @Operation fun addR2() { composite.add(r2) }
    @Operation fun r2Count(): Double? = counterIn(r2)

    // First use of counter "c" in one thread, r2 added in the other; afterwards r2 must hold "c"
    // (count 1 if r2 came first, 0 if the counter came first).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCompositeAddLostChildTest::inc) }
                    thread { actor(FindingCompositeAddLostChildTest::addR2) }
                }
                post { actor(FindingCompositeAddLostChildTest::r2Count) }
            }
        }
    }.ignoreIdentityHashMapNullKey().longFiniteLoops()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

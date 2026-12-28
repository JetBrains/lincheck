// Micrometer 1.18.0 — verifier's follow-up of FindingCompositeAddLostChildTest (F4): after the race, later increments
// and a later CompositeMeterRegistry.add(r3) do not link counter "c" to r2 either; r2 misses the meter for good.
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCompositeAddLostChildPermanentTest {
    companion object { init { MicrometerWarmUp.ensure() } }

    private val clock = ManualClock()
    private val r1 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val r2 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val r3 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val composite = CompositeMeterRegistry(clock).add(r1)

    @Operation fun inc() { composite.counter("c").increment() }
    @Operation fun addR2() { composite.add(r2) }
    @Operation fun addR3() { composite.add(r3) }
    @Operation fun r2Count(): Double? = counterIn(r2)

    // As FindingCompositeAddLostChildTest, then one more increment, a third registry and another increment:
    // r2 must count 2 (counter first) or 3 (r2 first).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCompositeAddLostChildPermanentTest::inc) }
                    thread { actor(FindingCompositeAddLostChildPermanentTest::addR2) }
                }
                post {
                    actor(FindingCompositeAddLostChildPermanentTest::inc)
                    actor(FindingCompositeAddLostChildPermanentTest::addR3)
                    actor(FindingCompositeAddLostChildPermanentTest::inc)
                    actor(FindingCompositeAddLostChildPermanentTest::r2Count)
                }
            }
        }
    }.ignoreIdentityHashMapNullKey().longFiniteLoops()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

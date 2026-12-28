// Micrometer 1.18.0 — AbstractCompositeMeter publishes its new children map through a plain field:
// an increment that runs while a registry is added can read the new map before its contents and lose
// the increment of a registry that was in the composite all along.
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCompositeChildrenPublicationTest {
    companion object { init { MicrometerWarmUp.ensure() } }

    private val clock = ManualClock()
    private val r1 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val r2 = SimpleMeterRegistry(FixedSimpleConfig(), clock)
    private val composite = CompositeMeterRegistry(clock).add(r1)

    @Operation fun inc() { composite.counter("c").increment() }
    @Operation fun addR2() { composite.add(r2) }
    @Operation fun r1Count(): Double? = counterIn(r1)

    // Counter "c" exists with its r1 child (count 1); r2 is added while the counter is incremented again.
    // r1 is in the composite throughout, so afterwards its counter must be 2 in every order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCompositeChildrenPublicationTest::inc) }
                parallel {
                    thread { actor(FindingCompositeChildrenPublicationTest::addR2) }
                    thread { actor(FindingCompositeChildrenPublicationTest::inc) }
                }
                post { actor(FindingCompositeChildrenPublicationTest::r1Count) }
            }
        }
    }.ignoreIdentityHashMapNullKey().longFiniteLoops()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

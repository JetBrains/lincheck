// ZIO 2.1.27 — zio.internal.BoundedHubSingle (Hub.bounded(1)): the capacity-one hub, one AtomicReference
// holding an immutable state plus an AtomicInteger index per subscription. Volatile accesses only, so the
// relaxed memory model cannot add behaviours; one test for plain interleaving bugs.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class BoundedHubSingleTest {
    private val hub = Hub.bounded<Int>(1)
    private val s1 = hub.subscribe()
    private val s2 = hub.subscribe()

    @Operation fun publish(@Param(name = "x") x: Int): Boolean = hub.publish(x)
    @Operation fun poll1(): Int? = s1.poll(-1)
    @Operation fun poll2(): Int? = s2.poll(-1)
    @Operation fun unsubscribe2() = s2.unsubscribe()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // The capacity-one counterpart of FindingUnboundedHubPollUnsubscribeTest.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(BoundedHubSingleTest::publish, 1) }
                    parallel {
                        thread { actor(BoundedHubSingleTest::poll2) }
                        thread { actor(BoundedHubSingleTest::unsubscribe2) }
                    }
                    post { actor(BoundedHubSingleTest::poll1) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Status: written and compiled, NOT run (call budget of the scouting pass).

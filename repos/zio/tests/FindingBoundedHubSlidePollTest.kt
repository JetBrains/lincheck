// ZIO 2.1.27 — zio.internal.BoundedHubPow2: a subscriber's poll() reads the value slot with a plain read and
// validates it afterwards with a volatile read of the slot's "sliding" stamp; slide() changes the stamp with
// a CAS and only then clears the slot with a plain write. Under the relaxed memory model the subscriber can
// see the cleared slot together with the old stamp and return null: neither a published value nor the default.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

class FindingBoundedHubSlidePollTest {
    private val hub = Hub.bounded<Int>(2)
    private val sub = hub.subscribe()

    @Operation fun publish(x: Int): Boolean = hub.publish(x)
    @Operation fun slide() = hub.slide()
    @Operation fun poll(): Int? = sub.poll(-1)

    // A full hub with one subscriber; the hub slides (drops the oldest value) while the subscriber polls.
    // Sequentially the poll returns 1 (before the slide) or 2 (after it).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingBoundedHubSlidePollTest::publish, 1); actor(FindingBoundedHubSlidePollTest::publish, 2) }
                parallel {
                    thread { actor(FindingBoundedHubSlidePollTest::slide) }
                    thread { actor(FindingBoundedHubSlidePollTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// ZIO 2.1.27 — zio.internal.UnboundedHub: poll() and unsubscribe() of the SAME subscription race.
// unsubscribe() reads the subscriber's head once and then decrements the pending-subscriber count of every
// node from that head to the tail; a poll() that already passed its `unsubscribed` check advances the head
// and decrements the count of the same node. The node is counted down twice, its value is cleared,
// and ANOTHER subscriber never receives it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

class FindingUnboundedHubPollUnsubscribeTest {
    private val hub = Hub.unbounded<Int>()
    private val s1 = hub.subscribe()
    private val s2 = hub.subscribe()

    @Operation fun publish(x: Int): Boolean = hub.publish(x)
    @Operation fun poll1(): Int? = s1.poll(-1)
    @Operation fun poll2(): Int? = s2.poll(-1)
    @Operation fun unsubscribe2() = s2.unsubscribe()

    // Two subscribers, one published value. The second subscriber polls while it is being unsubscribed;
    // afterwards the first subscriber polls: sequentially it always receives the value.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingUnboundedHubPollUnsubscribeTest::publish, 1) }
                parallel {
                    thread { actor(FindingUnboundedHubPollUnsubscribeTest::poll2) }
                    thread { actor(FindingUnboundedHubPollUnsubscribeTest::unsubscribe2) }
                }
                post { actor(FindingUnboundedHubPollUnsubscribeTest::poll1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

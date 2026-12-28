// ZIO 2.1.27 — zio.internal.BoundedHubPow2 (Hub.bounded(2)), the array-backed hub behind zio.Hub.bounded:
// AtomicIntegerArrays for the sequence numbers, the per-slot subscriber counts and the "sliding" stamps,
// a plain Object[] for the values, lazySet for the sequence number of a released slot.
// Two subscriptions; `slide` and `pollUpTo` are left out here: they have their own tests (FindingBoundedHub*Test).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class BoundedHubTest {
    private val hub = Hub.bounded<Int>(2)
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
        // The store-buffering shape: a subscriber releases a slot (lazySet of its sequence number) and then
        // checks for emptiness, while the publisher publishes and then checks for fullness.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(BoundedHubTest::unsubscribe2)
                        actor(BoundedHubTest::publish, 1)
                        actor(BoundedHubTest::publish, 2)
                    }
                    parallel {
                        thread { actor(BoundedHubTest::poll1); actor(BoundedHubTest::poll1) }
                        thread { actor(BoundedHubTest::publish, 3); actor(BoundedHubTest::publish, 4) }
                    }
                }
            }
        }
        // The bounded counterpart of FindingUnboundedHubPollUnsubscribeTest: a subscription is polled while
        // it is being unsubscribed; the other subscriber must still receive the value.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(BoundedHubTest::publish, 1) }
                    parallel {
                        thread { actor(BoundedHubTest::poll2) }
                        thread { actor(BoundedHubTest::unsubscribe2) }
                    }
                    post { actor(BoundedHubTest::poll1) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

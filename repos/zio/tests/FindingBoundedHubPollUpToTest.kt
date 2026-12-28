// ZIO 2.1.27 — zio.internal.BoundedHubPow2: Subscription.pollUpTo() gives up when one of the slots it wants
// is still being published: the retry branch re-reads the subscriber index into a NEW local that shadows the
// loop variable, the loop variable stays advanced past the unpublished slot, the next round computes size 0
// and the method returns an empty chunk although an earlier, completely published value is available.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

class FindingBoundedHubPollUpToTest {
    private val hub = Hub.bounded<Int>(2)
    private val sub = hub.subscribe()

    @Operation fun publish(x: Int): Boolean = hub.publish(x)
    @Operation fun pollUpTo2(): List<Int?> = chunkToList(sub.pollUpTo(2))

    // One value is in the hub; a second one is published while the subscriber polls in bulk.
    // Sequentially the bulk poll returns [1] (before the second publish) or [1, 2] (after it).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingBoundedHubPollUpToTest::publish, 1) }
                parallel {
                    thread { actor(FindingBoundedHubPollUpToTest::publish, 2) }
                    thread { actor(FindingBoundedHubPollUpToTest::pollUpTo2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// ZIO 2.1.27 — zio.internal.BoundedHubPow2: the bulk form of FindingBoundedHubSlidePollTest, with a bulk poll of
// ONE value so that the sequential specification stays valid when the poll races with slide():
// sequentially pollUpTo(1) returns [1] (before the slide) or [2] (after it); the relaxed-memory result is [null]
// (BoundedHubPow2.scala:289-290 read the slot and then the sliding stamp, :305-306 accept the slot's content).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

class FindingBoundedHubSlidePollUpTo1Test {
    private val hub = Hub.bounded<Int>(2)
    private val sub = hub.subscribe()

    @Operation fun publish(x: Int): Boolean = hub.publish(x)
    @Operation fun slide() = hub.slide()
    @Operation fun pollUpTo1(): List<Int?> = chunkToList(sub.pollUpTo(1))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingBoundedHubSlidePollUpTo1Test::publish, 1); actor(FindingBoundedHubSlidePollUpTo1Test::publish, 2) }
                parallel {
                    thread { actor(FindingBoundedHubSlidePollUpTo1Test::slide) }
                    thread { actor(FindingBoundedHubSlidePollUpTo1Test::pollUpTo1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Status: written after the last hunt-* call of the scouting pass: NOT compiled, NOT run.
// Expected by analysis only: classic PASS, sc PASS, jmm FAIL with `pollUpTo1(): [null]`.

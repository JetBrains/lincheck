// ZIO 2.1.27 — zio.internal.BoundedHubPow2: the bulk variant of FindingBoundedHubSlidePollTest.
// pollUpTo() has the same "plain read of the slot, then volatile read of the sliding stamp" validation,
// so the chunk it returns (what zio.Hub's takeAll / takeUpTo hand to the user) can contain null.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

class FindingBoundedHubSlidePollUpToTest {
    private val hub = Hub.bounded<Int>(2)
    private val sub = hub.subscribe()

    @Operation fun publish(x: Int): Boolean = hub.publish(x)
    @Operation fun slide() = hub.slide()
    @Operation fun pollUpTo2(): List<Int?> = chunkToList(sub.pollUpTo(2))

    // Sequentially the bulk poll returns [1, 2] (before the slide) or [2] (after it).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingBoundedHubSlidePollUpToTest::publish, 1); actor(FindingBoundedHubSlidePollUpToTest::publish, 2) }
                parallel {
                    thread { actor(FindingBoundedHubSlidePollUpToTest::slide) }
                    thread { actor(FindingBoundedHubSlidePollUpToTest::pollUpTo2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Outcome (see RESULT.md): jmm reports [null, 2], the relaxed-memory result, but the class does NOT isolate it:
// sc and classic fail too, with [1]. The bulk poll is not atomic with respect to slide() (it takes 1, the slide
// then drops 2), which this test's sequential specification wrongly demands. Kept as a record, not as evidence;
// FindingBoundedHubSlidePollTest is the clean test.

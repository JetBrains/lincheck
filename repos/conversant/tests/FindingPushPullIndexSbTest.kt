// Conversant Disruptor 1.2.21 — PushPullConcurrentQueue: the minimized jmm failure of PushPullConcurrentQueueTest
// (store buffering between the two LongAdder cursors). A checker false positive, see RESULT.md.
import com.conversantmedia.util.concurrent.PushPullConcurrentQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPushPullIndexSbTest {
    private val q = PushPullConcurrentQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while the producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingPushPullIndexSbTest::offer, 0) }
                parallel {
                    thread { actor(FindingPushPullIndexSbTest::poll); actor(FindingPushPullIndexSbTest::poll) }
                    thread { actor(FindingPushPullIndexSbTest::offer, 1); actor(FindingPushPullIndexSbTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

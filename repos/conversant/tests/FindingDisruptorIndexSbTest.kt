// Conversant Disruptor 1.2.21 — DisruptorBlockingQueue: the scenario of FindingPushPullIndexSbTest on the
// multi-producer, multi-consumer queue (store buffering between the two LongAdder cursors). A checker false positive.
import com.conversantmedia.util.concurrent.DisruptorBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDisruptorIndexSbTest {
    private val q = DisruptorBlockingQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; one thread polls twice while another offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingDisruptorIndexSbTest::offer, 0) }
                parallel {
                    thread { actor(FindingDisruptorIndexSbTest::poll); actor(FindingDisruptorIndexSbTest::poll) }
                    thread { actor(FindingDisruptorIndexSbTest::offer, 1); actor(FindingDisruptorIndexSbTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

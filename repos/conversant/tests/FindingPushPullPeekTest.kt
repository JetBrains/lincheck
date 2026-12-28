// Conversant Disruptor 1.2.21 — PushPullBlockingQueue: the consumer's peek() returns an element
// that its next poll() does not find.
import com.conversantmedia.util.concurrent.PushPullBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPushPullPeekTest {
    private val q = PushPullBlockingQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    // An empty queue; the single producer offers once while the single consumer peeks and then polls.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPushPullPeekTest::offer, 1) }
                    thread { actor(FindingPushPullPeekTest::peek); actor(FindingPushPullPeekTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

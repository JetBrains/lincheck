// Conversant Disruptor 1.2.21 — DisruptorBlockingQueue.peek() returns an element that the same thread's
// next poll() does not find (the second symptom of F1, on the multi-producer, multi-consumer queue).
import com.conversantmedia.util.concurrent.DisruptorBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDisruptorPeekUnpublishedTest {
    private val q = DisruptorBlockingQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()

    // An empty queue; one thread offers once while another peeks and then polls.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDisruptorPeekUnpublishedTest::offer, 1) }
                    thread { actor(FindingDisruptorPeekUnpublishedTest::peek); actor(FindingDisruptorPeekUnpublishedTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

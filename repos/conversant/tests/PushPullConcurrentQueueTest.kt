// Conversant Disruptor 1.2.21 — PushPullConcurrentQueue (the algorithm of PushPullBlockingQueue):
// one producer, one consumer, random scenarios. peek is covered by FindingPushPullPeekTest.
import com.conversantmedia.util.concurrent.PushPullConcurrentQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "Transfers from a single thread writer to a single thread reader" (class Javadoc):
 * `offer` is bound to one producer thread, `poll` to one consumer thread.
 */
class PushPullConcurrentQueueTest {
    private val q = PushPullConcurrentQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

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

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

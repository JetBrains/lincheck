// Conversant Disruptor 1.2.21 — MultithreadConcurrentQueue (the algorithm of DisruptorBlockingQueue):
// offer/poll from any thread, random scenarios. peek is covered by FindingDisruptorPeekNullTest.
import com.conversantmedia.util.concurrent.MultithreadConcurrentQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "This is the disruptor implemented for multiple simultaneous reader and writer threads."
 * Capacity 2 (a power of two, kept as is), so that full and empty queues and slot reuse occur.
 */
class MultithreadConcurrentQueueTest {
    private val q = MultithreadConcurrentQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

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

// Conversant Disruptor 1.2.21 — MPMCBlockingQueue (Vyukov's bounded MPMC queue: a volatile sequence per cell
// publishes a plain `entry` field): offer/poll from any thread, random scenarios.
import com.conversantmedia.util.concurrent.MPMCBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "Alternative implementation for benchmarking purposes"; it implements `BlockingQueue`. Capacity 2.
 */
class MPMCBlockingQueueTest {
    private val q = MPMCBlockingQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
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

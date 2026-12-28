// Jetty 12.1.16 — BlockingArrayQueue with random scenarios, for the `classic` checker: the queue is lock-based
// (every shared access of the tested operations is under the head lock, the tail lock or both, or is the
// AtomicInteger `_size`), and lock-heavy random scenarios time out under the event-structure checker
// (BlockingArrayQueueTest has the custom scenarios that `jmm` explores). Capacity 1, growing to at most 3.
import org.eclipse.jetty.util.BlockingArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class BlockingArrayQueueRandomTest {
    private val q = BlockingArrayQueue.newInstance<Int>(1, 3)

    @Operation fun offer(@Param(name = "x") x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()
    @Operation fun size(): Int = q.size
    @Operation fun remove(@Param(name = "x") x: Int): Boolean = q.remove(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = BlockingArrayQueue.newInstance<Int>(1, 3)
            check(warm.offer(1) && warm.offer(2) && warm.peek() == 1 && warm.remove(2) && warm.poll() == 1)
        }
    }
}

// Lucene 10.6.1 — org.apache.lucene.util.hnsw.BlockingFloatHeap, a lock-based bounded min-heap of floats.
// offer/peek/size take the lock for the whole operation; poll reads `size` before taking the lock.
// Here at most one thread polls at a time (nonParallelGroup), so the only unlocked access left is
// that `size > 0` read against concurrent offers. Two concurrent polls: FindingBlockingFloatHeapPollTest.
import org.apache.lucene.util.hnsw.BlockingFloatHeap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:5")
class BlockingFloatHeapTest {
    private val heap = BlockingFloatHeap(2)

    @Operation fun offer(@Param(name = "v") v: Int): Float = heap.offer(v.toFloat())

    // The bulk form MultiLeafKnnCollector uses: values in ascending order.
    @Operation fun offerTwo(@Param(name = "v") v: Int): Float =
        heap.offer(floatArrayOf(v.toFloat(), (v + 1).toFloat()), 2)

    // null: IllegalStateException("The heap is empty").
    @Operation(nonParallelGroup = "poller")
    fun poll(): Float? = try { heap.poll() } catch (e: IllegalStateException) { null }

    @Operation fun peek(): Float = heap.peek()
    @Operation fun size(): Int = heap.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // 8 x 1000 timed out under sc and jmm (the lock makes every invocation long): 3 x 250.
            randomScenarios = 3
            invocationsPerScenario = 250
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

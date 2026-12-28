// Lucene 10.6.1 — BlockingFloatHeap.poll() checks `size > 0` before taking the lock.
// Two threads poll a heap that holds one element: both pass the check, both remove "the head",
// and the heap's size ends at -1.
import org.apache.lucene.util.hnsw.BlockingFloatHeap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBlockingFloatHeapPollTest {
    private val heap = BlockingFloatHeap(2)

    @Operation fun offer(v: Int): Float = heap.offer(v.toFloat())

    // null: IllegalStateException("The heap is empty").
    @Operation fun poll(): Float? = try { heap.poll() } catch (e: IllegalStateException) { null }

    @Operation fun size(): Int = heap.size()

    // One element; two threads poll it; size() afterwards.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingBlockingFloatHeapPollTest::offer, 5) }
                parallel {
                    thread { actor(FindingBlockingFloatHeapPollTest::poll) }
                    thread { actor(FindingBlockingFloatHeapPollTest::poll) }
                }
                post { actor(FindingBlockingFloatHeapPollTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

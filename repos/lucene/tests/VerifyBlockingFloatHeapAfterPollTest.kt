// Verifier's check of F1's consequence: after the racing polls leave `size` at -1,
// the next offer goes into the unused slot 0 and is lost to size() and poll().
import org.apache.lucene.util.hnsw.BlockingFloatHeap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class VerifyBlockingFloatHeapAfterPollTest {
    private val heap = BlockingFloatHeap(2)

    @Operation fun offer(v: Int): Float = heap.offer(v.toFloat())

    // null: IllegalStateException("The heap is empty").
    @Operation fun poll(): Float? = try { heap.poll() } catch (e: IllegalStateException) { null }

    @Operation fun size(): Int = heap.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(VerifyBlockingFloatHeapAfterPollTest::offer, 5) }
                parallel {
                    thread { actor(VerifyBlockingFloatHeapAfterPollTest::poll) }
                    thread { actor(VerifyBlockingFloatHeapAfterPollTest::poll) }
                }
                post {
                    actor(VerifyBlockingFloatHeapAfterPollTest::size)
                    actor(VerifyBlockingFloatHeapAfterPollTest::offer, 7)
                    actor(VerifyBlockingFloatHeapAfterPollTest::size)
                    actor(VerifyBlockingFloatHeapAfterPollTest::poll)
                    actor(VerifyBlockingFloatHeapAfterPollTest::offer, 9)
                    actor(VerifyBlockingFloatHeapAfterPollTest::poll)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}

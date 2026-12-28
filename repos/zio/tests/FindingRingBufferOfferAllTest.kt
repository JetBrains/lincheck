// ZIO 2.1.27 — zio.internal.RingBuffer.offerAll: the bulk offer reads `head` before `tail`; when a poll and
// an offer of another thread complete between the two reads, the computed size exceeds the capacity,
// the number of elements to enqueue becomes negative and `tail` is moved BACKWARDS by a CAS.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.MutableConcurrentQueue

class FindingRingBufferOfferAllTest {
    private val q = MutableConcurrentQueue.bounded<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll(-1)
    /** Offers one element with the bulk operation and returns the number of rejected elements (0 or 1). */
    @Operation fun offerAll1(x: Int): Int = q.offerAll(scalaIterableOf(x)).size()
    @Operation fun size(): Int = q.size()
    @Operation fun drain(): List<Int?> = chunkToList(q.pollUpTo(4))

    // A full queue of capacity 2; one thread offers in bulk while another polls and offers.
    // In every sequential order the queue holds two elements at the end.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingRingBufferOfferAllTest::offer, 1); actor(FindingRingBufferOfferAllTest::offer, 2) }
                parallel {
                    thread { actor(FindingRingBufferOfferAllTest::offerAll1, 7) }
                    thread { actor(FindingRingBufferOfferAllTest::poll); actor(FindingRingBufferOfferAllTest::offer, 3) }
                }
                post { actor(FindingRingBufferOfferAllTest::size); actor(FindingRingBufferOfferAllTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

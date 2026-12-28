// ZIO 2.1.27 — zio.internal.RingBuffer.offerAll, the mild form of FindingRingBufferOfferAllTest:
// the size computed from a stale `head` and a fresh `tail` equals the capacity, and the bulk offer
// rejects its element although the queue of capacity 2 never held more than one element.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.MutableConcurrentQueue

class FindingRingBufferOfferAllFullTest {
    private val q = MutableConcurrentQueue.bounded<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll(-1)
    /** Offers one element with the bulk operation and returns the number of rejected elements (0 or 1). */
    @Operation fun offerAll1(x: Int): Int = q.offerAll(scalaIterableOf(x)).size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingRingBufferOfferAllFullTest::offer, 1) }
                parallel {
                    thread { actor(FindingRingBufferOfferAllFullTest::offerAll1, 7) }
                    thread { actor(FindingRingBufferOfferAllFullTest::poll); actor(FindingRingBufferOfferAllFullTest::offer, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Status: written and compiled, NOT run (call budget of the scouting pass).

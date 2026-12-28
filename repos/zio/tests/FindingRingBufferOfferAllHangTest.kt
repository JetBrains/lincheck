// ZIO 2.1.27 — zio.internal.RingBuffer.offerAll, the consequence of FindingRingBufferOfferAllTest:
// once `tail` has been moved backwards, the slot at the new tail carries a sequence number greater than
// the tail, and every later offer() re-reads the unchanged tail forever (RingBuffer.scala:219-224).
// Sequentially the final offer returns false (the queue is full); here it never returns.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.MutableConcurrentQueue

class FindingRingBufferOfferAllHangTest {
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
                initial { actor(FindingRingBufferOfferAllHangTest::offer, 1); actor(FindingRingBufferOfferAllHangTest::offer, 2) }
                parallel {
                    thread { actor(FindingRingBufferOfferAllHangTest::offerAll1, 7) }
                    thread { actor(FindingRingBufferOfferAllHangTest::poll); actor(FindingRingBufferOfferAllHangTest::offer, 3) }
                }
                post { actor(FindingRingBufferOfferAllHangTest::offer, 9) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Status: run with the classic checker only (`hunt-run ... classic`); sc and jmm were not run.

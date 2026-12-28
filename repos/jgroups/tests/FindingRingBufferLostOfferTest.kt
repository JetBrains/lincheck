// JGroups 5.5.8.Final — ConcurrentBlockingRingBuffer: an offer() that returned true is lost when it runs inside
// a poll() of a full buffer, and the buffer stays wedged afterwards (poll() sees "empty", offer() sees "full").
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.jgroups.util.ConcurrentBlockingRingBuffer
import org.junit.Test

class FindingRingBufferLostOfferTest {
    // Non-blocking (block_on_empty = block_on_full = false), capacity 2.
    private val q = ConcurrentBlockingRingBuffer<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // A full buffer [1, 2]; the single consumer polls while one producer offers 3.
    // The operations after the parallel part show what is left in the buffer.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingRingBufferLostOfferTest::offer, 1)
                    actor(FindingRingBufferLostOfferTest::offer, 2)
                }
                parallel {
                    thread { actor(FindingRingBufferLostOfferTest::poll) }
                    thread { actor(FindingRingBufferLostOfferTest::offer, 3) }
                }
                post {
                    actor(FindingRingBufferLostOfferTest::poll)
                    actor(FindingRingBufferLostOfferTest::poll)
                    actor(FindingRingBufferLostOfferTest::offer, 4)
                    actor(FindingRingBufferLostOfferTest::poll)
                    actor(FindingRingBufferLostOfferTest::offer, 5)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

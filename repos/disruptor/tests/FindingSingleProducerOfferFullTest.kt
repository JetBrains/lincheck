// LMAX Disruptor 4.0.0 — single-producer RingBuffer(2): tryPublishEvent() reports "insufficient capacity"
// for a ring that a completed consumer step has made room in, while that consumer's next step finds the ring empty.
import com.lmax.disruptor.BusySpinWaitStrategy
import com.lmax.disruptor.RingBuffer
import com.lmax.disruptor.Sequence
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSingleProducerOfferFullTest {
    private val ring = RingBuffer.createSingleProducer(Events.FACTORY, 2, BusySpinWaitStrategy())
    private val barrier = ring.newBarrier()
    private val consumed = Sequence()

    init {
        ring.addGatingSequences(consumed)
    }

    @Operation(nonParallelGroup = "producer")
    fun offer(value: Int): Boolean = ring.tryPublishEvent(Events.SET, value)

    @Operation(nonParallelGroup = "consumer")
    fun poll(): Int? {
        val next = consumed.get() + 1
        if (barrier.cursor < next) return null
        val value = ring.get(next).value
        consumed.set(next)
        return value
    }

    // One event in a ring of 2; the consumer polls twice while the producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSingleProducerOfferFullTest::offer, 1) }
                parallel {
                    thread { actor(FindingSingleProducerOfferFullTest::poll); actor(FindingSingleProducerOfferFullTest::poll) }
                    thread { actor(FindingSingleProducerOfferFullTest::offer, 2); actor(FindingSingleProducerOfferFullTest::offer, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

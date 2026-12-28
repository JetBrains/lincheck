// LMAX Disruptor 4.0.0 — RingBuffer over a SingleProducerSequencer used as a bounded SPSC queue.
// Producer: tryPublishEvent. Consumer: the manual protocol of the RingBuffer.get Javadoc —
// read the published cursor, read the event, advance the own (gating) sequence.
// Contract: SingleProducerSequencer is "Not safe for use from multiple threads" (one producer);
// a consumer sequence is advanced by its owner only (one consumer).
import com.lmax.disruptor.BusySpinWaitStrategy
import com.lmax.disruptor.RingBuffer
import com.lmax.disruptor.Sequence
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "value", gen = IntGen::class, conf = "1:3")
class SingleProducerQueueTest {
    private val ring = RingBuffer.createSingleProducer(Events.FACTORY, 2, BusySpinWaitStrategy())
    private val barrier = ring.newBarrier()
    private val consumed = Sequence()

    init {
        ring.addGatingSequences(consumed)
    }

    @Operation(nonParallelGroup = "producer")
    fun offer(@Param(name = "value") value: Int): Boolean = ring.tryPublishEvent(Events.SET, value)

    @Operation(nonParallelGroup = "consumer")
    fun poll(): Int? {
        val next = consumed.get() + 1
        if (barrier.cursor < next) return null
        val value = ring.get(next).value
        consumed.set(next)
        return value
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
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

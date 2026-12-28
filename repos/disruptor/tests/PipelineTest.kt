// LMAX Disruptor 4.0.0 — a two-stage consumer chain on a single-producer RingBuffer:
// stage A tracks the cursor, stage B tracks stage A through ring.newBarrier(sequenceOfA)
// (ProcessingSequenceBarrier -> FixedSequenceGroup -> Util.getMinimumSequence), and the producer
// is gated on stage B only, as the Disruptor DSL sets a chain up.
// Stage A rewrites the event in place (+10); stage B must see the rewritten value, exactly once and in order.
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
class PipelineTest {
    private val ring = RingBuffer.createSingleProducer(Events.FACTORY, 2, BusySpinWaitStrategy())
    private val sequenceA = Sequence()
    private val sequenceB = Sequence()
    private val barrierA = ring.newBarrier()
    private val barrierB = ring.newBarrier(sequenceA)

    init {
        ring.addGatingSequences(sequenceB)
    }

    @Operation(nonParallelGroup = "producer")
    fun offer(@Param(name = "value") value: Int): Boolean = ring.tryPublishEvent(Events.SET, value)

    /** Stage A: adds 10 to the next published event; returns the value it found, or null if none is published. */
    @Operation(nonParallelGroup = "stageA")
    fun stageA(): Int? {
        val next = sequenceA.get() + 1
        if (barrierA.cursor < next) return null
        val event = ring.get(next)
        val value = event.value
        event.value = value + 10
        sequenceA.set(next)
        return value
    }

    /** Stage B: consumes the next event stage A has finished with. */
    @Operation(nonParallelGroup = "stageB")
    fun stageB(): Int? {
        val next = sequenceB.get() + 1
        if (barrierB.cursor < next) return null
        val value = ring.get(next).value
        sequenceB.set(next)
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

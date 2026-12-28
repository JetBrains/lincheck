// LMAX Disruptor 4.0.0 — RingBuffer over a MultiProducerSequencer used as a bounded MPSC queue.
// Producers (any thread): tryPublishEvent. Consumer (one thread): the library's EventPoller,
// taking one event per call.
// PollState.GATING means "a producer has claimed the next slot but has not published it yet";
// a BatchEventProcessor spins in that state, and so does poll() here, because the claimed slot
// already belongs to the queue: reporting "empty" for it would not be linearizable even under SC.
import com.lmax.disruptor.BusySpinWaitStrategy
import com.lmax.disruptor.EventPoller
import com.lmax.disruptor.RingBuffer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "value", gen = IntGen::class, conf = "1:3")
class MultiProducerQueueTest {
    private val ring = RingBuffer.createMultiProducer(Events.FACTORY, 2, BusySpinWaitStrategy())
    private val poller = ring.newPoller()

    init {
        ring.addGatingSequences(poller.sequence)
    }

    @Operation
    fun offer(@Param(name = "value") value: Int): Boolean = ring.tryPublishEvent(Events.SET, value)

    @Operation(nonParallelGroup = "consumer")
    fun poll(): Int? {
        var seen = 0
        while (true) {
            val state = poller.poll(EventPoller.Handler { event, _, _ -> seen = event.value; false })
            when (state) {
                EventPoller.PollState.PROCESSING -> return seen
                EventPoller.PollState.IDLE -> return null
                else -> Thread.onSpinWait()
            }
        }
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

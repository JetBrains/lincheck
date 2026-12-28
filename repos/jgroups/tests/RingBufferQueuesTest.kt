// JGroups 5.5.8.Final — the two bounded MPSC queues of the message bundlers (org.jgroups.util),
// checked for linearizability under sequential consistency and under the relaxed Java memory model.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.jgroups.util.ConcurrentBlockingRingBuffer
import org.jgroups.util.ConcurrentLinkedBlockingQueue
import org.junit.Test
import java.util.concurrent.BlockingQueue

/**
 * Both classes are documented as multi-producer / single-consumer queues:
 * "Note that this class is designed for a single consumer and has undefined behavior if multiple consumers are used."
 * (ConcurrentBlockingRingBuffer) and "Designed for multiple producers, but only a single consumer."
 * (ConcurrentLinkedBlockingQueue). `offer` may run on any thread, `poll`/`drainTo` only on the consumer thread.
 * Non-blocking instances (block_on_empty = block_on_full = false), capacity 2.
 * `size()`/`isEmpty()`/`peek()` are left out (size counts claimed slots; peek() always returns null).
 */
abstract class BundlerQueueTestBase(private val q: BlockingQueue<Int>) {
    protected fun doOffer(x: Int): Boolean = q.offer(x)
    protected fun doPoll(): Int? = q.poll()
    protected fun doDrain(): List<Int> {
        val l = ArrayList<Int>()
        q.drainTo(l)
        return l
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 2
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

@Param(name = "v", gen = IntGen::class, conf = "1:9")
class ConcurrentBlockingRingBufferTest : BundlerQueueTestBase(ConcurrentBlockingRingBuffer<Int>(2)) {
    @Operation fun offer(@Param(name = "v") x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun drainTo() = doDrain()
}

@Param(name = "v", gen = IntGen::class, conf = "1:9")
class ConcurrentLinkedBlockingQueueTest : BundlerQueueTestBase(ConcurrentLinkedBlockingQueue<Int>(2, false, false)) {
    @Operation fun offer(@Param(name = "v") x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun drainTo() = doDrain()
}

/**
 * The same ring buffer with a single producer thread: rules out the documented multi-producer effect
 * (class Javadoc: "the consumer saw array[1]=null, array[2]=null, array[3]=el3 ... returns on the first element
 * because it is null"), which the MPSC test above hits first.
 */
@Param(name = "v", gen = IntGen::class, conf = "1:9")
class ConcurrentBlockingRingBufferSpscTest : BundlerQueueTestBase(ConcurrentBlockingRingBuffer<Int>(2)) {
    @Operation(nonParallelGroup = "producer") fun offer(@Param(name = "v") x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun drainTo() = doDrain()
}

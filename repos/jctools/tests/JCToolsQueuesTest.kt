// JCTools 4.0.7 — array and linked queues, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
import org.jctools.queues.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Queue

/**
 * Common shape of the queue tests: the subclass declares which operations may run in parallel
 * (JCTools queues restrict the number of producer and consumer threads), the base class runs the checkers.
 */
abstract class QueueTestBase(private val q: Queue<Int>, private val spec: Class<*>) {
    protected fun doOffer(x: Int): Boolean = q.offer(x)
    protected fun doPoll(): Int? = q.poll()
    protected fun doPeek(): Int? = q.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            sequentialSpecification = spec
        }
    }

    /** The mature model checker: interleavings over real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    /** The experimental (event-structure) checker under sequential consistency. */
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    /** The experimental checker under the relaxed Java memory model. */
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

open class SequentialQueue(private val capacity: Int) {
    private val q = ArrayDeque<Int>()
    fun offer(x: Int): Boolean = if (q.size == capacity) false else { q.addLast(x); true }
    fun poll(): Int? = q.removeFirstOrNull()
    fun peek(): Int? = q.firstOrNull()
}
class SequentialQueue2 : SequentialQueue(2)
class SequentialQueue4 : SequentialQueue(4)
class SequentialUnboundedQueue : SequentialQueue(Int.MAX_VALUE)

// SpscArrayQueue rounds the capacity up to at least 4.
class SpscArrayQueueTest : QueueTestBase(SpscArrayQueue<Int>(4), SequentialQueue4::class.java) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

class MpscArrayQueueTest : QueueTestBase(MpscArrayQueue<Int>(2), SequentialQueue2::class.java) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

class MpmcArrayQueueTest : QueueTestBase(MpmcArrayQueue<Int>(2), SequentialQueue2::class.java) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation fun poll() = doPoll()
    @Operation fun peek() = doPeek()
}

class MpscLinkedQueueTest : QueueTestBase(MpscLinkedQueue<Int>(), SequentialUnboundedQueue::class.java) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

class SpscLinkedQueueTest : QueueTestBase(SpscLinkedQueue<Int>(), SequentialUnboundedQueue::class.java) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

class MpscUnboundedArrayQueueTest : QueueTestBase(MpscUnboundedArrayQueue<Int>(2), SequentialUnboundedQueue::class.java) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

// The AtomicReferenceArray-based twin of MpmcArrayQueue: the same algorithm,
// but a consumer clears its slot with lazySet (a release write) instead of a plain store.
class MpmcAtomicArrayQueueTest : QueueTestBase(org.jctools.queues.atomic.MpmcAtomicArrayQueue<Int>(2), SequentialQueue2::class.java) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation fun poll() = doPoll()
    @Operation fun peek() = doPeek()
}

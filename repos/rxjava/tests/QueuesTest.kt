// RxJava 3.1.12 — the lazySet-based queues of io.reactivex.rxjava3.operators and internal.queue,
// checked for linearizability under sequential consistency and under the relaxed Java memory model.
// The sequential specification is the test class itself, run sequentially (Lincheck's default).
import io.reactivex.rxjava3.internal.queue.MpscLinkedQueue
import io.reactivex.rxjava3.operators.SpscArrayQueue
import io.reactivex.rxjava3.operators.SpscLinkedArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

abstract class RxQueueTestBase {
    protected open fun options(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    /** The mature model checker: interleavings over real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    /** The experimental (event-structure) checker under sequential consistency. */
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    /** The experimental checker under the relaxed Java memory model. */
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// "A Single-Producer-Single-Consumer queue backed by a pre-allocated buffer": one producer, one consumer.
// Capacity 2 is already a power of two, so the queue really holds two elements.
class SpscArrayQueueTest : RxQueueTestBase() {
    private val q = SpscArrayQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
}

// "A single-producer single-consumer array-backed queue which can allocate new arrays in case the consumer
// is slower than the producer": unbounded; islands of 8 slots (the minimum).
class SpscLinkedArrayQueueTest : RxQueueTestBase() {
    private val q = SpscLinkedArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    // The random scenarios never fill an island; this one makes the producer link a second island
    // (8th and 9th offer) while the consumer walks over the HAS_NEXT marker.
    override fun options(): LincheckSettings = super.options().apply {
        scenarioGeneration {
            addCustomScenario {
                initial { repeat(7) { actor(SpscLinkedArrayQueueTest::offer, it) } }
                parallel {
                    thread { actor(SpscLinkedArrayQueueTest::offer, 7); actor(SpscLinkedArrayQueueTest::offer, 8) }
                    thread { repeat(4) { actor(SpscLinkedArrayQueueTest::poll) } }
                }
                post { repeat(6) { actor(SpscLinkedArrayQueueTest::poll) } }
            }
        }
    }
}

// "A multi-producer single consumer unbounded queue": offer from any thread, poll from one thread.
class MpscLinkedQueueTest : RxQueueTestBase() {
    private val q = MpscLinkedQueue<Int>()

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty
}

// reactor-core 3.8.8 — the queues behind reactor.util.concurrent.Queues, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
// The queue classes are package-private, hence the package of this file.
package reactor.util.concurrent

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Queue

/**
 * Common shape of the queue tests.
 * `Queues` documents its queues as "1-producer/1-consumer ready" (`unboundedMultiproducer()` as
 * multi-producer/single-consumer), so the subclasses bind producer-side and consumer-side operations
 * to non-parallel groups. The test class itself, run sequentially, is the specification.
 */
abstract class QueueTestBase(private val q: Queue<Int>) {
    protected fun doOffer(x: Int): Boolean = q.offer(x)
    protected fun doPoll(): Int? = q.poll()
    protected fun doPeek(): Int? = q.peek()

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

// The bounded SPSC queue of Queues.get(n) / small() / xs(). Capacity 2 keeps "full" reachable in small
// scenarios; the public factory builds the same class with a capacity of at least 8
// (see FindingSpscArrayQueueOfferFullTest for the public-API form).
class SpscArrayQueueTest : QueueTestBase(SpscArrayQueue<Int>(2)) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

// The unbounded SPSC queue of Queues.unbounded(linkSize): arrays of 8 slots linked through a 9th slot.
class SpscLinkedArrayQueueTest : QueueTestBase(SpscLinkedArrayQueue<Int>(8)) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()

    // Random 2x2 scenarios never fill a link. With 7 elements queued, the next offer links a new array
    // unless it already sees the consumer's progress: these scenarios race the consumer against that link.
    override fun options(): LincheckSettings = super.options()
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { repeat(7) { actor(SpscLinkedArrayQueueTest::offer, it) } }
                    parallel {
                        thread {
                            actor(SpscLinkedArrayQueueTest::offer, 7)
                            actor(SpscLinkedArrayQueueTest::offer, 8)
                        }
                        thread { repeat(8) { actor(SpscLinkedArrayQueueTest::poll) } }
                    }
                    post { repeat(2) { actor(SpscLinkedArrayQueueTest::poll) } }
                }
                addCustomScenario {
                    initial { repeat(7) { actor(SpscLinkedArrayQueueTest::offer, it) } }
                    parallel {
                        thread {
                            actor(SpscLinkedArrayQueueTest::offer, 7)
                            actor(SpscLinkedArrayQueueTest::offer, 8)
                        }
                        thread {
                            actor(SpscLinkedArrayQueueTest::poll)
                            actor(SpscLinkedArrayQueueTest::peek)
                            actor(SpscLinkedArrayQueueTest::poll)
                        }
                    }
                    post { repeat(8) { actor(SpscLinkedArrayQueueTest::poll) } }
                }
            }
        }
}

// The unbounded MPSC queue of Queues.unboundedMultiproducer().
class MpscLinkedQueueTest : QueueTestBase(MpscLinkedQueue<Int>()) {
    @Operation fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()

    // Two producers against the consumer.
    override fun options(): LincheckSettings = super.options()
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread {
                            actor(MpscLinkedQueueTest::offer, 1)
                            actor(MpscLinkedQueueTest::offer, 2)
                        }
                        thread { actor(MpscLinkedQueueTest::offer, 3) }
                        thread {
                            actor(MpscLinkedQueueTest::poll)
                            actor(MpscLinkedQueueTest::peek)
                            actor(MpscLinkedQueueTest::poll)
                        }
                    }
                    post { repeat(2) { actor(MpscLinkedQueueTest::poll) } }
                }
            }
        }
}

// The one-element SPSC queue of Queues.one().
class OneQueueTest : QueueTestBase(Queues.OneQueue<Int>()) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

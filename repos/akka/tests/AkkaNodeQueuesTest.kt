// akka-actor 2.8.8 — the two Vyukov-style multiple-producer single-consumer node queues behind Akka's
// non-blocking mailboxes (SingleConsumerOnlyUnboundedMailbox, NonBlockingBoundedMailbox), the scheduler and
// the affinity pool, checked for linearizability under sequential consistency and under the relaxed JMM.
import akka.dispatch.AbstractBoundedNodeQueue
import akka.dispatch.AbstractNodeQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Both classes are abstract only so that Akka can subclass them with a fixed element type; nothing is overridden.
class IntNodeQueue : AbstractNodeQueue<Int>()
class IntBoundedNodeQueue(capacity: Int) : AbstractBoundedNodeQueue<Int>(capacity)

/**
 * `AbstractNodeQueue`: `add` "can be used from any thread", `peek` and `poll` "only from the consumer thread".
 * `isEmpty` ("true if queue was empty at some point in the past") and `count` ("an upper bound ... may
 * spuriously return smaller values") promise less than linearizability and are left out.
 */
class AkkaNodeQueueTest {
    private val q = IntNodeQueue()

    @Operation fun add(x: Int) = q.add(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // The consumer empties the queue while a producer refills it: the consumer's release write of the tail
        // and volatile read of the head, against the producer's exchange of the head and release write of `next`.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(AkkaNodeQueueTest::add, 1) }
                    parallel {
                        thread { actor(AkkaNodeQueueTest::poll); actor(AkkaNodeQueueTest::poll); actor(AkkaNodeQueueTest::peek) }
                        thread { actor(AkkaNodeQueueTest::add, 2); actor(AkkaNodeQueueTest::add, 3) }
                    }
                    post { actor(AkkaNodeQueueTest::poll); actor(AkkaNodeQueueTest::poll) }
                }
            }
        }
        // Two producers race for the head while the consumer follows the `next` links they publish.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(AkkaNodeQueueTest::add, 1); actor(AkkaNodeQueueTest::add, 2) }
                        thread { actor(AkkaNodeQueueTest::add, 3) }
                        thread { actor(AkkaNodeQueueTest::poll); actor(AkkaNodeQueueTest::poll) }
                    }
                    post { actor(AkkaNodeQueueTest::poll); actor(AkkaNodeQueueTest::poll) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * `AbstractBoundedNodeQueue` with capacity 2: "multiple-producer single-consumer"; `add` returns false when full.
 * `size` ("an approximation") is left out; `isEmpty` has its own class, `BoundedNodeQueueIsEmptyTest`.
 */
class AkkaBoundedNodeQueueTest {
    private val q = IntBoundedNodeQueue(2)

    @Operation fun add(x: Int): Boolean = q.add(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // A full queue is drained while a producer refills it: every `add` decides "full or not" from the plain
        // `count` fields of the nodes it reaches through the volatile enqueue and dequeue pointers.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(AkkaBoundedNodeQueueTest::add, 1); actor(AkkaBoundedNodeQueueTest::add, 2) }
                    parallel {
                        thread { actor(AkkaBoundedNodeQueueTest::poll); actor(AkkaBoundedNodeQueueTest::poll) }
                        thread { actor(AkkaBoundedNodeQueueTest::add, 3); actor(AkkaBoundedNodeQueueTest::add, 4) }
                    }
                    post { actor(AkkaBoundedNodeQueueTest::poll); actor(AkkaBoundedNodeQueueTest::poll) }
                }
            }
        }
        // Two producers and the consumer: a producer reads the `count` of a node that the other producer
        // initialised with plain writes and that only the consumer's CAS turned into the dequeue pointer.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(AkkaBoundedNodeQueueTest::add, 1); actor(AkkaBoundedNodeQueueTest::add, 2) }
                        thread { actor(AkkaBoundedNodeQueueTest::add, 3); actor(AkkaBoundedNodeQueueTest::add, 4) }
                        thread { actor(AkkaBoundedNodeQueueTest::poll); actor(AkkaBoundedNodeQueueTest::poll) }
                    }
                    post { actor(AkkaBoundedNodeQueueTest::poll); actor(AkkaBoundedNodeQueueTest::poll) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

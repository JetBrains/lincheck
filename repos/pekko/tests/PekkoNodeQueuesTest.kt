// pekko-actor_2.13 2.0.0 — the two Vyukov-style multiple-producer single-consumer node queues behind Pekko's
// non-blocking mailboxes (SingleConsumerOnlyUnboundedMailbox, NonBlockingBoundedMailbox), the scheduler and
// the affinity pool, checked for linearizability under sequential consistency and under the relaxed JMM.
//
// What differs from Akka 2.8.8 (tested in the first run with sun.misc.Unsafe): Pekko 2.0 accesses the fields
// through VarHandles. The consumer-side reads of the tail and of every `next` link are now `getAcquire`
// (Akka: getObjectVolatile); the writes stay release writes (`setRelease`, Akka: putOrderedObject).
import org.apache.pekko.dispatch.AbstractBoundedNodeQueue
import org.apache.pekko.dispatch.AbstractNodeQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Both classes are abstract only so that Pekko can subclass them with a fixed element type; nothing is overridden.
class IntNodeQueue : AbstractNodeQueue<Int>()
class IntBoundedNodeQueue(capacity: Int) : AbstractBoundedNodeQueue<Int>(capacity)

/**
 * `AbstractNodeQueue`: `add` "can be used from any thread", `peek` and `poll` "only from the consumer thread".
 * `isEmpty` has its own class (`PekkoNodeQueueIsEmptyTest`); `count` ("an upper bound ... may spuriously return
 * smaller values") promises less than linearizability and is left out.
 */
class PekkoNodeQueueTest {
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
            // The consumer empties the queue while a producer refills it: the consumer's release write of the
            // tail and acquire read of `next`, against the producer's exchange of the head and release write of
            // `next`; `Node.value` is a plain field written before the node is published.
            addCustomScenario {
                initial { actor(PekkoNodeQueueTest::add, 2) }
                parallel {
                    thread { actor(PekkoNodeQueueTest::poll); actor(PekkoNodeQueueTest::poll); actor(PekkoNodeQueueTest::peek) }
                    thread { actor(PekkoNodeQueueTest::add, 3); actor(PekkoNodeQueueTest::add, 4) }
                }
                post { actor(PekkoNodeQueueTest::poll); actor(PekkoNodeQueueTest::poll) }
            }
            // Two producers race for the head while the consumer follows the `next` links they publish.
            addCustomScenario {
                parallel {
                    thread { actor(PekkoNodeQueueTest::add, 2); actor(PekkoNodeQueueTest::add, 3) }
                    thread { actor(PekkoNodeQueueTest::add, 4) }
                    thread { actor(PekkoNodeQueueTest::poll); actor(PekkoNodeQueueTest::poll) }
                }
                post { actor(PekkoNodeQueueTest::poll); actor(PekkoNodeQueueTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * `AbstractBoundedNodeQueue` with capacity 2: "Lock-free bounded non-blocking multiple-producer single-consumer
 * queue"; `add` returns false when the queue is full ("Over capacity—couldn't add the node").
 * `size` ("an approximation") is left out; `isEmpty` reads the enqueue pointer before the dequeue pointer and is
 * not linearizable under plain interleavings (first run, akka F2, BY-DESIGN; the code is unchanged), so it is left out.
 */
class PekkoBoundedNodeQueueTest {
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
            // A full queue is drained while a producer refills it: every `add` decides "full or not" from the plain
            // `count` fields of the nodes it reaches through the volatile enqueue and dequeue pointers; the
            // consumer reaches each new node through an acquire read of `next`.
            addCustomScenario {
                initial { actor(PekkoBoundedNodeQueueTest::add, 2); actor(PekkoBoundedNodeQueueTest::add, 3) }
                parallel {
                    thread { actor(PekkoBoundedNodeQueueTest::poll); actor(PekkoBoundedNodeQueueTest::poll) }
                    thread { actor(PekkoBoundedNodeQueueTest::add, 4); actor(PekkoBoundedNodeQueueTest::add, 5) }
                }
                post { actor(PekkoBoundedNodeQueueTest::poll); actor(PekkoBoundedNodeQueueTest::poll) }
            }
            // Two producers and the consumer: a producer reads the `count` of a node that the other producer
            // initialised with plain writes and that only the consumer's CAS turned into the dequeue pointer.
            addCustomScenario {
                parallel {
                    thread { actor(PekkoBoundedNodeQueueTest::add, 2); actor(PekkoBoundedNodeQueueTest::add, 3) }
                    thread { actor(PekkoBoundedNodeQueueTest::add, 4); actor(PekkoBoundedNodeQueueTest::add, 5) }
                    thread { actor(PekkoBoundedNodeQueueTest::poll); actor(PekkoBoundedNodeQueueTest::poll) }
                }
                post { actor(PekkoBoundedNodeQueueTest::poll); actor(PekkoBoundedNodeQueueTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

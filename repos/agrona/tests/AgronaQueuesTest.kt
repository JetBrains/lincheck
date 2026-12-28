// Agrona 2.7.1 — the concurrent queues of org.agrona.concurrent, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
//
// Agrona 2.x reaches jdk.internal.misc.Unsafe through org.agrona.UnsafeApi, so every run needs
//   HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED"
import org.agrona.concurrent.ManyToManyConcurrentArrayQueue
import org.agrona.concurrent.ManyToOneConcurrentArrayQueue
import org.agrona.concurrent.ManyToOneConcurrentLinkedQueue
import org.agrona.concurrent.OneToOneConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Queue

/**
 * Common shape of the queue tests. The specification is the test class itself, run sequentially.
 *
 * The many-producer queues document that `poll`/`peek` may return `null` while an `offer` of *another* producer
 * is in progress ("This queue breaks the contract for peek and poll ..."), and the many-to-many queue says the
 * same about an in-progress `poll`. To test only what is promised, the randomly generated scenarios bind the
 * producer operations to one thread and the consumer operations to one thread (an in-progress operation of the
 * only producer is then indistinguishable from one that has not started), and the many-producer /
 * many-consumer code paths are covered by custom scenarios in which the other role is quiescent.
 */
abstract class AgronaQueueTestBase(private val q: Queue<Int>) {
    protected fun doOffer(x: Int): Boolean = q.offer(x)
    protected fun doPoll(): Int? = q.poll()
    protected fun doPeek(): Int? = q.peek()

    protected open fun LincheckSettings.customScenarios(): LincheckSettings = this

    private fun options() = LincheckSettings {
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
        .customScenarios()

    /** The mature model checker: interleavings over real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    /** The experimental (event-structure) checker under sequential consistency. */
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    /** The experimental checker under the relaxed Java memory model. */
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// "One producer to one consumer concurrent queue that is array backed."
class OneToOneConcurrentArrayQueueTest : AgronaQueueTestBase(OneToOneConcurrentArrayQueue<Int>(2)) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()
}

// "Many producer to one consumer concurrent queue that is array backed."
class ManyToOneConcurrentArrayQueueTest : AgronaQueueTestBase(ManyToOneConcurrentArrayQueue<Int>(2)) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()

    // Two producers race for the two slots; the consumer runs only after both have finished.
    override fun LincheckSettings.customScenarios() = apply {
        scenarioGeneration {
            addCustomScenario {
                parallel {
                    thread { actor(ManyToOneConcurrentArrayQueueTest::offer, 1); actor(ManyToOneConcurrentArrayQueueTest::offer, 2) }
                    thread { actor(ManyToOneConcurrentArrayQueueTest::offer, 3); actor(ManyToOneConcurrentArrayQueueTest::offer, 4) }
                }
                post {
                    actor(ManyToOneConcurrentArrayQueueTest::poll)
                    actor(ManyToOneConcurrentArrayQueueTest::poll)
                    actor(ManyToOneConcurrentArrayQueueTest::poll)
                }
            }
        }
    }
}

// "Many producer to many consumer concurrent queue that is array backed."
class ManyToManyConcurrentArrayQueueTest : AgronaQueueTestBase(ManyToManyConcurrentArrayQueue<Int>(2)) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()

    override fun LincheckSettings.customScenarios() = apply {
        scenarioGeneration {
            // Two producers race for the two slots; the consumers run only after both have finished.
            addCustomScenario {
                parallel {
                    thread { actor(ManyToManyConcurrentArrayQueueTest::offer, 1); actor(ManyToManyConcurrentArrayQueueTest::offer, 2) }
                    thread { actor(ManyToManyConcurrentArrayQueueTest::offer, 3); actor(ManyToManyConcurrentArrayQueueTest::offer, 4) }
                }
                post {
                    actor(ManyToManyConcurrentArrayQueueTest::poll)
                    actor(ManyToManyConcurrentArrayQueueTest::poll)
                    actor(ManyToManyConcurrentArrayQueueTest::poll)
                }
            }
            // Two consumers race for the two elements; the producers are quiescent.
            addCustomScenario {
                initial { actor(ManyToManyConcurrentArrayQueueTest::offer, 1); actor(ManyToManyConcurrentArrayQueueTest::offer, 2) }
                parallel {
                    thread { actor(ManyToManyConcurrentArrayQueueTest::poll); actor(ManyToManyConcurrentArrayQueueTest::poll) }
                    thread { actor(ManyToManyConcurrentArrayQueueTest::poll) }
                }
                post { actor(ManyToManyConcurrentArrayQueueTest::offer, 3); actor(ManyToManyConcurrentArrayQueueTest::poll) }
            }
        }
    }
}

// "Concurrent linked Queue that can be used from many producers and a single consumer."
class ManyToOneConcurrentLinkedQueueTest : AgronaQueueTestBase(ManyToOneConcurrentLinkedQueue<Int>()) {
    @Operation(nonParallelGroup = "producer") fun offer(x: Int) = doOffer(x)
    @Operation(nonParallelGroup = "consumer") fun poll() = doPoll()
    @Operation(nonParallelGroup = "consumer") fun peek() = doPeek()

    // Two producers race on the tail; the consumer runs only after both have finished.
    override fun LincheckSettings.customScenarios() = apply {
        scenarioGeneration {
            addCustomScenario {
                initial { actor(ManyToOneConcurrentLinkedQueueTest::offer, 0); actor(ManyToOneConcurrentLinkedQueueTest::poll) }
                parallel {
                    thread { actor(ManyToOneConcurrentLinkedQueueTest::offer, 1); actor(ManyToOneConcurrentLinkedQueueTest::offer, 2) }
                    thread { actor(ManyToOneConcurrentLinkedQueueTest::offer, 3) }
                }
                post {
                    actor(ManyToOneConcurrentLinkedQueueTest::poll)
                    actor(ManyToOneConcurrentLinkedQueueTest::poll)
                    actor(ManyToOneConcurrentLinkedQueueTest::poll)
                    actor(ManyToOneConcurrentLinkedQueueTest::poll)
                }
            }
        }
    }
}

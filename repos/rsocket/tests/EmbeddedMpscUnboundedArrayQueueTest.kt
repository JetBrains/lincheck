// rsocket-core 1.1.5 — io.rsocket.internal.jctools.queues.MpscUnboundedArrayQueue, the JCTools copy embedded in
// rsocket-core (the queue behind UnboundedProcessor). Contract (MessagePassingQueue.java:110-125): offer is
// "Called from a producer thread", poll/peek "Called from the consumer thread"; BaseMpscLinkedArrayQueue.poll:
// "This implementation is correct for single consumer thread use only." poll returns null "iff empty".
// A chunk size of 2 makes every second offer link a new chunk (resize, JUMP, nextBuffer).
// isEmpty()/size() are left out: "This method's accuracy is subject to concurrent modifications" (line 151-152).
import io.rsocket.internal.jctools.queues.MpscUnboundedArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SequentialUnboundedQueue {
    private val q = ArrayDeque<Int>()
    fun offer(x: Int): Boolean { q.addLast(x); return true }
    fun poll(): Int? = q.removeFirstOrNull()
    fun peek(): Int? = q.firstOrNull()
}

class EmbeddedMpscUnboundedArrayQueueTest {
    private val q = MpscUnboundedArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            sequentialSpecification = SequentialUnboundedQueue::class.java
            // Two producers race on the resize of the first chunk while the consumer polls;
            // the consumer then follows the JUMP into the new chunk.
            addCustomScenario {
                initial { actor(EmbeddedMpscUnboundedArrayQueueTest::offer, 1) }
                parallel {
                    thread { actor(EmbeddedMpscUnboundedArrayQueueTest::offer, 2); actor(EmbeddedMpscUnboundedArrayQueueTest::poll) }
                    thread { actor(EmbeddedMpscUnboundedArrayQueueTest::offer, 3) }
                }
                post {
                    actor(EmbeddedMpscUnboundedArrayQueueTest::poll)
                    actor(EmbeddedMpscUnboundedArrayQueueTest::poll)
                    actor(EmbeddedMpscUnboundedArrayQueueTest::poll)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

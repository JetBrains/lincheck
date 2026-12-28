// pekko-actor_2.13 2.0.0 — BoundedNodeMessageQueue, the message queue of NonBlockingBoundedMailbox, mixes in
// MultipleConsumerSemantics, "a marker trait for message queues which support multiple consumers, as is required by
// the BalancingDispatcher" (Mailbox.scala:529-533, 435-439). The BalancingDispatcher's configurator accepts every
// mailbox whose queue carries that marker (Dispatchers.scala:337-353) and lets all actors of the pool dequeue from one
// shared queue (BalancingDispatcher.scala:73). The queue's dequeue is AbstractBoundedNodeQueue.poll, whose pollNode
// moves the value into the old dummy node *after* the CAS of the dequeue pointer (AbstractBoundedNodeQueue.java:182-186).
// Here two threads dequeue concurrently, as two actors of a balancing pool would.
import org.apache.pekko.dispatch.BoundedNodeMessageQueue
import org.apache.pekko.dispatch.Envelope
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBoundedMessageQueueMultiConsumerTest {
    // Capacity 4 is never reached here, so `enqueue` never touches its receiver (only used to reach dead letters).
    private val q = BoundedNodeMessageQueue(4)

    @Operation fun enqueue(x: Int) = q.enqueue(null, Envelope(x, null))
    @Operation fun dequeue(): Int? = q.dequeue()?.message() as Int?

    // Two messages; two consumers dequeue one each, then one more dequeue finds the queue empty.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingBoundedMessageQueueMultiConsumerTest::enqueue, 2); actor(FindingBoundedMessageQueueMultiConsumerTest::enqueue, 3) }
                parallel {
                    thread { actor(FindingBoundedMessageQueueMultiConsumerTest::dequeue) }
                    thread { actor(FindingBoundedMessageQueueMultiConsumerTest::dequeue) }
                }
                post { actor(FindingBoundedMessageQueueMultiConsumerTest::dequeue) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

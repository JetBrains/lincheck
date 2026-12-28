// Hazelcast 5.7.0 — com.hazelcast.internal.util.concurrent.MPSCQueue ("Multi producer single consumer queue"):
// offer from any thread, poll/peek only by the single consumer, checked for linearizability under SC and the
// relaxed Java memory model. The put-stack is an AtomicReference (CAS), the take-stack is consumer-local.
import com.hazelcast.internal.util.concurrent.IdleStrategy
import com.hazelcast.internal.util.concurrent.MPSCQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class MPSCQueueTest {
    private val q = MPSCQueue<Int>(null as IdleStrategy?)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    // Random scenarios plus one custom scenario: two producer threads push onto the put-stack while the consumer
    // drains it in between, so the elements of one drain and of the next must still come out in offer order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(MPSCQueueTest::offer, 1) }
                parallel {
                    thread { actor(MPSCQueueTest::offer, 2); actor(MPSCQueueTest::offer, 3) }
                    thread { actor(MPSCQueueTest::offer, 4) }
                    thread { actor(MPSCQueueTest::poll); actor(MPSCQueueTest::poll); actor(MPSCQueueTest::peek) }
                }
                post { actor(MPSCQueueTest::poll); actor(MPSCQueueTest::poll); actor(MPSCQueueTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

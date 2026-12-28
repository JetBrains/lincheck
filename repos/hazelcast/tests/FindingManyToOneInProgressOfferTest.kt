// Hazelcast 5.7.0 — com.hazelcast.internal.util.concurrent.ManyToOneConcurrentArrayQueue: one producer is inside
// offer() (tail claimed by the CAS, element not yet stored) while the other thread completes its own offer and then
// polls: poll() returns null although the polling thread's own element is in the queue.
// Agrona's original documents this ("This queue breaks the contract for peek and poll in that it can return null
// when the queue has no item available but size could be greater than zero if an offer is in progress");
// the Hazelcast copy does not carry that sentence. Expected to fail under plain interleavings.
import com.hazelcast.internal.util.concurrent.ManyToOneConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingManyToOneInProgressOfferTest {
    private val q = ManyToOneConcurrentArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // Thread 2 is both a producer and the only consumer, which the many-to-one contract allows.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingManyToOneInProgressOfferTest::offer, 1) }
                    thread { actor(FindingManyToOneInProgressOfferTest::offer, 2); actor(FindingManyToOneInProgressOfferTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

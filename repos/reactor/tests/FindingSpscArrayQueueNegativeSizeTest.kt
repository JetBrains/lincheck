// reactor-core 3.8.8 — the bounded SPSC queue of Queues.get(n) (reactor.util.concurrent.SpscArrayQueue):
// right after polling the only element, the consumer can read size() == -1 and isEmpty() == false,
// because poll() takes the element from its slot before offer() has advanced the producer index.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.util.concurrent.Queues
import java.util.Queue

class FindingSpscArrayQueueNegativeSizeTest {
    private val q: Queue<Int> = Queues.get<Int>(8).get()

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun size(): Int = q.size
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty()

    // The producer offers one element into the empty queue; the consumer polls and then asks for the size.
    // Whatever the order, a size is 0 or 1 here, and the queue is empty once the element has been polled.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingSpscArrayQueueNegativeSizeTest::offer, 1) }
                    thread {
                        actor(FindingSpscArrayQueueNegativeSizeTest::poll)
                        actor(FindingSpscArrayQueueNegativeSizeTest::size)
                        actor(FindingSpscArrayQueueNegativeSizeTest::isEmpty)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}

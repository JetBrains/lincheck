// RxJava 3.1.12 — SpscArrayQueue: isEmpty() returns false for an empty queue.
// offer() publishes the element before the producer index (soElement, then soProducerIndex); a poll() that
// takes the element in between advances the consumer index past the producer index, and
// isEmpty() == (producerIndex == consumerIndex) is false until the producer finishes.
// This is a plain interleaving, not a relaxed-memory effect.
import io.reactivex.rxjava3.operators.SpscArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSpscArrayQueueIsEmptyTest {
    private val q = SpscArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty

    // The producer offers one element; the consumer polls and then asks whether the queue is empty.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSpscArrayQueueIsEmptyTest::offer, 1) }
                    thread {
                        actor(FindingSpscArrayQueueIsEmptyTest::poll)
                        actor(FindingSpscArrayQueueIsEmptyTest::isEmpty)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

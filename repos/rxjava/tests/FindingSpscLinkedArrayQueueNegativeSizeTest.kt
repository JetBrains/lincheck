// RxJava 3.1.12 — SpscLinkedArrayQueue: size() returns -1 (and isEmpty() returns false) for an empty queue.
// offer() publishes the element before the producer index (soElement, then soProducerIndex); a poll() that
// takes the element in between advances the consumer index past the producer index.
// This is a plain interleaving, not a relaxed-memory effect.
import io.reactivex.rxjava3.operators.SpscLinkedArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSpscLinkedArrayQueueNegativeSizeTest {
    private val q = SpscLinkedArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun size(): Int = q.size()

    // The producer offers one element; the consumer polls and then asks for the size.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSpscLinkedArrayQueueNegativeSizeTest::offer, 1) }
                    thread {
                        actor(FindingSpscLinkedArrayQueueNegativeSizeTest::poll)
                        actor(FindingSpscLinkedArrayQueueNegativeSizeTest::size)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

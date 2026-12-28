// RxJava 3.1.12 — SpscArrayQueue: offer() reports "full" for a queue that a completed poll() has made room in,
// while the consumer's next poll() reports "empty" (store buffering between the two lazySet slot writes).
import io.reactivex.rxjava3.operators.SpscArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSpscArrayQueueOfferFullTest {
    private val q = SpscArrayQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while the producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSpscArrayQueueOfferFullTest::offer, 0) }
                parallel {
                    thread { actor(FindingSpscArrayQueueOfferFullTest::poll); actor(FindingSpscArrayQueueOfferFullTest::poll) }
                    thread { actor(FindingSpscArrayQueueOfferFullTest::offer, 1); actor(FindingSpscArrayQueueOfferFullTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// reactor-core 3.8.8 — the bounded SPSC queue of Queues.get(n) (reactor.util.concurrent.SpscArrayQueue):
// offer() reports "full" although completed poll()s have made room, while the consumer, having drained the
// queue, finds it empty (store buffering between the lazySet slot writes of the two sides).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.util.concurrent.Queues
import java.util.Queue

class FindingSpscArrayQueueOfferFullTest {
    // The smallest bounded SPSC queue the public API hands out: Queues.get(n) rounds n up to at least 8.
    private val q: Queue<Int> = Queues.get<Int>(8).get()

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // 7 of the 8 slots are taken. The consumer polls 8 times (7 elements, then one more poll);
    // the producer offers twice (the 8th slot, then the slot the consumer's first poll has freed).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { repeat(7) { actor(FindingSpscArrayQueueOfferFullTest::offer, it) } }
                parallel {
                    thread { repeat(8) { actor(FindingSpscArrayQueueOfferFullTest::poll) } }
                    thread {
                        actor(FindingSpscArrayQueueOfferFullTest::offer, 7)
                        actor(FindingSpscArrayQueueOfferFullTest::offer, 8)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Queues and Hooks are initialised before a model checker is attached.
        init { ReactorWarmUp.ensure() }
    }
}

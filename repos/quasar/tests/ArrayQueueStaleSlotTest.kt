// Quasar 0.8.0 — ArrayQueue (buffer of bounded channels with several consumers; many producers, many consumers).
// Suspicion (plain interleaving, no relaxed memory needed): poll() advances `head` with a CAS and clears the
// slot only afterwards. In between a producer may claim the same slot for the next lap, and a second consumer
// that reaches that position before the producer has written it takes the stale element a second time.
import co.paralleluniverse.strands.queues.ArrayQueue
import co.paralleluniverse.strands.queues.BasicQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers (VarHandle lookups) happen here, before a checker is attached.
private fun warmUp() {
    val q: BasicQueue<Int> = ArrayQueue<Int>(1)
    q.enq(1); q.enq(2); q.poll(); q.poll(); q.enq(3); q.poll()
}

class ArrayQueueStaleSlotTest {
    // Capacity 1 keeps the scenario minimal: the lap that reuses the slot is the very next position.
    private val q: BasicQueue<Int> = ArrayQueue<Int>(1)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation fun poll(): Int? = q.poll()

    // The queue holds 1; two consumers poll while a producer enqueues 2; a final poll looks for what is left.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ArrayQueueStaleSlotTest::enq, 1) }
                parallel {
                    thread { actor(ArrayQueueStaleSlotTest::poll) }
                    thread { actor(ArrayQueueStaleSlotTest::poll) }
                    thread { actor(ArrayQueueStaleSlotTest::enq, 2) }
                }
                post { actor(ArrayQueueStaleSlotTest::poll) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// Quasar 0.8.0 — ArrayQueue, the stale-slot scenario of ArrayQueueStaleSlotTest with capacity 2,
// the smallest ArrayQueue that Channels.newChannel creates (bounded channel with several consumers).
// With capacity N a second consumer reaches the reused slot after N-1 further polls.
import co.paralleluniverse.strands.queues.ArrayQueue
import co.paralleluniverse.strands.queues.BasicQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers (VarHandle lookups) happen here, before a checker is attached.
private fun warmUp() {
    val q: BasicQueue<Int> = ArrayQueue<Int>(2)
    q.enq(1); q.enq(2); q.enq(3); q.poll(); q.enq(3); q.poll(); q.poll(); q.poll()
}

class ArrayQueueStaleSlotCap2Test {
    private val q: BasicQueue<Int> = ArrayQueue<Int>(2)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation fun poll(): Int? = q.poll()

    // After the initial part the queue holds 2 (head = 1, tail = 2).
    // Intended interleaving: thread 1 takes 2 and stops before clearing its slot; thread 3 enqueues 3 and
    // claims the slot of 2 for 4 without writing it yet; thread 2 polls 3 and then the stale 2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 30_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ArrayQueueStaleSlotCap2Test::enq, 1)
                    actor(ArrayQueueStaleSlotCap2Test::enq, 2)
                    actor(ArrayQueueStaleSlotCap2Test::poll)
                }
                parallel {
                    thread { actor(ArrayQueueStaleSlotCap2Test::poll) }
                    thread { actor(ArrayQueueStaleSlotCap2Test::poll); actor(ArrayQueueStaleSlotCap2Test::poll) }
                    thread { actor(ArrayQueueStaleSlotCap2Test::enq, 3); actor(ArrayQueueStaleSlotCap2Test::enq, 4) }
                }
                post { actor(ArrayQueueStaleSlotCap2Test::poll) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// Quasar 0.8.0 — SingleConsumerArrayObjectQueue (bounded channel buffer, many producers, one consumer).
// Suspicion: deq() clears the slot with a plain store and then advances `head` with VarHandle.setOpaque
// (it was Unsafe.putOrderedLong before the 0.8.0 VarHandle port). A producer that sees the new head reuses
// the slot with a volatile store; nothing orders the consumer's plain `null` before it.
import co.paralleluniverse.strands.queues.BasicSingleConsumerQueue
import co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Runs every code path once before a checker is attached: class loading and the static initialisers
// (VarHandle lookups, co.paralleluniverse.common.util.Debug) stay out of the explored executions.
private fun warmUp() {
    val q: BasicSingleConsumerQueue<Int> = SingleConsumerArrayObjectQueue<Int>(2)
    q.enq(1); q.enq(2); q.enq(3); q.hasNext(); q.poll(); q.enq(3); q.poll(); q.poll(); q.poll(); q.hasNext()
}

class ScArrayClearVsEnqTest {
    private val q: BasicSingleConsumerQueue<Int> = SingleConsumerArrayObjectQueue<Int>(2)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    // Consumer-side emptiness check: one volatile read of the head slot, the same read poll() starts with.
    @Operation(nonParallelGroup = "consumer") fun hasNext(): Boolean = q.hasNext()

    // Full queue of capacity 2; the consumer polls once while a producer enqueues into the freed slot.
    // Afterwards the consumer polls the second element and asks whether the third one is there.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ScArrayClearVsEnqTest::enq, 1); actor(ScArrayClearVsEnqTest::enq, 2) }
                parallel {
                    thread { actor(ScArrayClearVsEnqTest::poll) }
                    thread { actor(ScArrayClearVsEnqTest::enq, 3) }
                }
                post { actor(ScArrayClearVsEnqTest::poll); actor(ScArrayClearVsEnqTest::hasNext) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

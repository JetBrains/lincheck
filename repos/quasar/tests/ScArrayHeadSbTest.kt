// Quasar 0.8.0 — SingleConsumerArrayObjectQueue: enq() reports "full" for a queue a completed poll() has made room in.
// Suspicion: store buffering between the consumer (setOpaque of `head`, then volatile read of the next slot)
// and the producer (volatile write of that slot, then volatile read of `head`).
import co.paralleluniverse.strands.queues.BasicSingleConsumerQueue
import co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers happen here, before a checker is attached.
private fun warmUp() {
    val q: BasicSingleConsumerQueue<Int> = SingleConsumerArrayObjectQueue<Int>(2)
    q.enq(1); q.enq(2); q.enq(3); q.poll(); q.enq(3); q.poll(); q.poll(); q.poll()
}

class ScArrayHeadSbTest {
    private val q: BasicSingleConsumerQueue<Int> = SingleConsumerArrayObjectQueue<Int>(2)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while one producer enqueues twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ScArrayHeadSbTest::enq, 0) }
                parallel {
                    thread { actor(ScArrayHeadSbTest::poll); actor(ScArrayHeadSbTest::poll) }
                    thread { actor(ScArrayHeadSbTest::enq, 1); actor(ScArrayHeadSbTest::enq, 2) }
                }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

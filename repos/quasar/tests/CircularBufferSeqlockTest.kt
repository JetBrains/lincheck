// Quasar 0.8.0 — CircularObjectBuffer (buffer of DISPLACE channels), single producer, built-in consumer.
// Suspicion: Consumer.poll0() reads the slot with a plain array load and validates it afterwards with a
// volatile read of `tail` (a sequence-lock without a fence); the producer bumps `tail` (volatile) and then
// stores the slot with VarHandle.setOpaque. A plain load is not ordered before a later volatile load.
import co.paralleluniverse.strands.queues.BasicQueue
import co.paralleluniverse.strands.queues.CircularObjectBuffer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers (VarHandle lookups) happen here, before a checker is attached.
private fun warmUp() {
    val q: BasicQueue<Int> = CircularObjectBuffer<Int>(1, true)
    q.enq(1); q.enq(2); q.poll(); q.poll(); q.enq(3); q.poll()
}

class CircularBufferSeqlockTest {
    // Capacity 1 is what Channels.newChannel(1, OverflowPolicy.DISPLACE, true, true) creates.
    private val q: BasicQueue<Int> = CircularObjectBuffer<Int>(1, true)

    @Operation(nonParallelGroup = "producer") fun enq(x: Int): Boolean = q.enq(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // The buffer holds 1; the producer displaces it with 2 while the consumer polls; then the consumer polls again.
    // Sequentially the two polls return (1, 2) or (2, null).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(CircularBufferSeqlockTest::enq, 1) }
                parallel {
                    thread { actor(CircularBufferSeqlockTest::poll) }
                    thread { actor(CircularBufferSeqlockTest::enq, 2) }
                }
                post { actor(CircularBufferSeqlockTest::poll) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

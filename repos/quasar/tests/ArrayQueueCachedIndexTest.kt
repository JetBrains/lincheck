// Quasar 0.8.0 — ArrayQueue (many producers, many consumers): the producers share the plain field `cachedHead`.
// Suspicion (plain interleaving, no relaxed memory needed): preEnq() refreshes the cache with
// `cachedHead = head` and then decides on a second read of the *field*; another producer can store an older
// head in between, and enq() reports "full" although a completed poll() has made room.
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

class ArrayQueueCachedIndexTest {
    // Capacity 2 is the smallest ArrayQueue that Channels.newChannel creates (multi-consumer channels).
    private val q: BasicQueue<Int> = ArrayQueue<Int>(2)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation fun poll(): Int? = q.poll()

    // Full queue; one producer tries to enqueue while another thread polls and then enqueues itself.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ArrayQueueCachedIndexTest::enq, 1); actor(ArrayQueueCachedIndexTest::enq, 2) }
                parallel {
                    thread { actor(ArrayQueueCachedIndexTest::enq, 3) }
                    thread { actor(ArrayQueueCachedIndexTest::poll); actor(ArrayQueueCachedIndexTest::enq, 4) }
                }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

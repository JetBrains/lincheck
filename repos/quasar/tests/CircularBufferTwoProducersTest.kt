// Quasar 0.8.0 — CircularObjectBuffer in multi-producer mode (singleProducer = false, the default of
// Channels.newChannel(n, OverflowPolicy.DISPLACE)), built-in consumer.
// Suspicion (plain interleaving, no relaxed memory needed): `lastWritten` only counts completed enq() calls,
// so the consumer's "wait for enq to complete" loop lets it read slot `head` although the producer that
// claimed that slot has not written it yet; poll() then returns null and skips the element for good.
import co.paralleluniverse.strands.queues.BasicQueue
import co.paralleluniverse.strands.queues.CircularObjectBuffer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers (VarHandle lookups) happen here, before a checker is attached.
private fun warmUp() {
    val q: BasicQueue<Int> = CircularObjectBuffer<Int>(2, false)
    q.enq(1); q.enq(2); q.poll(); q.poll(); q.poll(); q.enq(3); q.poll()
}

class CircularBufferTwoProducersTest {
    private val q: BasicQueue<Int> = CircularObjectBuffer<Int>(2, false)

    @Operation fun enq(x: Int): Boolean = q.enq(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // Two producers enqueue one element each into an empty buffer of capacity 2 (nothing is displaced);
    // the second producer's thread is also the consumer and polls after its own enq() has returned.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(CircularBufferTwoProducersTest::enq, 1) }
                    thread { actor(CircularBufferTwoProducersTest::enq, 2); actor(CircularBufferTwoProducersTest::poll) }
                }
                post { actor(CircularBufferTwoProducersTest::poll); actor(CircularBufferTwoProducersTest::poll) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

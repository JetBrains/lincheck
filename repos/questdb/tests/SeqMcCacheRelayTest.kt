// QuestDB MPSequence + MCSequence over a RingQueue of 4 slots (never full here), two subscriber threads.
// Suspicion: MCSequence.next() takes the "available up to" bound from the shared plain field `cache`
// (written by another subscriber with putOrderedLong after *its* volatile reads of the publisher's flags)
// and then skips its own volatile reads. A subscriber that gets a cursor this way has no happens-before
// edge from the publisher's plain writes into the slot, so it may read the slot as it was before publication.
// IntSlot.v is -1 until something is published to the slot: poll() == -1 is a value nobody offered.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Two threads: the publishing thread also polls (it refreshes `cache` and then loses the CAS on `value`).
class SeqMcCacheRelayTest {
    private val q = MpMcRing(4)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(SeqMcCacheRelayTest::offer, 1) }
                parallel {
                    thread { actor(SeqMcCacheRelayTest::offer, 2); actor(SeqMcCacheRelayTest::poll) }
                    thread { actor(SeqMcCacheRelayTest::poll); actor(SeqMcCacheRelayTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Three threads: one publisher and two subscribers, the shape of QuestDB's own ConcurrentTest.testDoneMemBarrier.
class SeqMcCacheRelay3Test {
    private val q = MpMcRing(4)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(SeqMcCacheRelay3Test::offer, 1) }
                parallel {
                    thread { actor(SeqMcCacheRelay3Test::offer, 2) }
                    thread { actor(SeqMcCacheRelay3Test::poll); actor(SeqMcCacheRelay3Test::poll) }
                    thread { actor(SeqMcCacheRelay3Test::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

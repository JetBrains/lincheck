// QuestDB MPSequence + MCSequence over a RingQueue of 2 slots, one publisher thread and one subscriber thread.
// Suspicion: MCSequence.done()/MPSequence.done() publish with putOrderedInt (a release write) and the other
// side checks with volatile reads, so "full" and "empty" can both be reported for a queue that is neither
// (store buffering).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SeqMpMcFullEmptyTest {
    private val q = MpMcRing(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of 2 slots; the subscriber polls twice while the publisher offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(SeqMpMcFullEmptyTest::offer, 0) }
                parallel {
                    thread { actor(SeqMpMcFullEmptyTest::poll); actor(SeqMpMcFullEmptyTest::poll) }
                    thread { actor(SeqMpMcFullEmptyTest::offer, 1); actor(SeqMpMcFullEmptyTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

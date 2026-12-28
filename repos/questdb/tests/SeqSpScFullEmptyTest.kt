// Control for SeqMpMcFullEmptyTest: the same scenario on SPSequence + SCSequence,
// whose done() is a volatile write on both sides (no release write, so no store buffering is expected).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SeqSpScFullEmptyTest {
    private val q = SpScRing(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(SeqSpScFullEmptyTest::offer, 0) }
                parallel {
                    thread { actor(SeqSpScFullEmptyTest::poll); actor(SeqSpScFullEmptyTest::poll) }
                    thread { actor(SeqSpScFullEmptyTest::offer, 1); actor(SeqSpScFullEmptyTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

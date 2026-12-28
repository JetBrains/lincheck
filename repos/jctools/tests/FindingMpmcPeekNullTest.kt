// JCTools 4.0.7 — MpmcArrayQueue: peek() returns null although the queue is never empty.
import org.jctools.queues.MpmcArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMpmcPeekNullTest {
    private val q = MpmcArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()

    // Two elements; one thread polls once while another peeks: an element is always present.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingMpmcPeekNullTest::offer, 1); actor(FindingMpmcPeekNullTest::offer, 2) }
                parallel {
                    thread { actor(FindingMpmcPeekNullTest::poll) }
                    thread { actor(FindingMpmcPeekNullTest::peek) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

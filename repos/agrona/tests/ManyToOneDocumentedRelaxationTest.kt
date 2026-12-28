// Agrona 2.7.1 — the relaxation the many-producer queues document, shown on ManyToOneConcurrentArrayQueue:
// "This queue breaks the contract for peek and poll in that it can return null when the queue has no item
// available but size could be greater than zero if an offer is in progress."
// One producer is inside offer() (tail claimed, element not yet stored) while the other thread completes its own
// offer and then polls: poll() returns null. Expected to fail under plain interleavings — BY-DESIGN; this is why
// the random scenarios of AgronaQueuesTest.kt keep all producer operations on one thread.
import org.agrona.concurrent.ManyToOneConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ManyToOneDocumentedRelaxationTest {
    private val q = ManyToOneConcurrentArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ManyToOneDocumentedRelaxationTest::offer, 1) }
                    thread { actor(ManyToOneDocumentedRelaxationTest::offer, 2); actor(ManyToOneDocumentedRelaxationTest::poll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

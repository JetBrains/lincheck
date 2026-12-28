// akka-actor 2.8.8 — AbstractBoundedNodeQueue.isEmpty() is `getEnq() == getDeq()` (AbstractBoundedNodeQueue.java:128-130):
// it reads the enqueue pointer first and the dequeue pointer second, so an `add` and a `poll` that fall between
// the two reads make it report "empty" for a queue that held an element the whole time.
// The method has no Javadoc; Akka exposes it as MessageQueue.hasMessages ("Indicates whether this queue is non-empty").
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BoundedNodeQueueIsEmptyTest {
    private val q = IntBoundedNodeQueue(2)

    @Operation fun add(x: Int): Boolean = q.add(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation fun isEmpty(): Boolean = q.isEmpty()

    // One element; a thread adds a second one and polls the first while another thread asks isEmpty().
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(BoundedNodeQueueIsEmptyTest::add, 1) }
                parallel {
                    thread { actor(BoundedNodeQueueIsEmptyTest::add, 2); actor(BoundedNodeQueueIsEmptyTest::poll) }
                    thread { actor(BoundedNodeQueueIsEmptyTest::isEmpty) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

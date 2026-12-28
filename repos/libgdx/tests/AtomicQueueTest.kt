// libGDX 1.14.2 — com.badlogic.gdx.utils.AtomicQueue: a bounded single-producer / single-consumer ring buffer on
// two AtomicIntegers and an AtomicReferenceArray (AtomicQueue.java:31-61). "A queue that allows one thread to call
// put(Object) and another thread to call poll(). Multiple threads must not call these methods." (lines 28-29):
// `put` and `poll` are bound to two non-parallel groups. A queue of capacity 3 holds 2 elements (one slot stays free
// to tell full from empty, line 48).
import com.badlogic.gdx.utils.AtomicQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AtomicQueueTest {
    private val q = AtomicQueue<Int>(3)

    @Operation(nonParallelGroup = "producer")
    fun put(x: Int): Boolean = q.put(x)

    @Operation(nonParallelGroup = "consumer")
    fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // Full queue: the consumer frees slots while the producer refills them, across the wrap-around.
            addCustomScenario {
                initial { actor(AtomicQueueTest::put, 1); actor(AtomicQueueTest::put, 2) }
                parallel {
                    thread { actor(AtomicQueueTest::poll); actor(AtomicQueueTest::poll) }
                    thread { actor(AtomicQueueTest::put, 3); actor(AtomicQueueTest::put, 4) }
                }
                post { actor(AtomicQueueTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// airlift concurrent 305 — DynamicSizeBoundQueue: getSize() is documented to be "no larger than max size plus the
// size of one element if forcePut is not used" (DynamicSizeBoundQueue.java:81-88). offer() first adds the element's
// size to the shared counter and only then checks it and takes it back when the queue was full (lines 108-131),
// so a rejected offer is counted while it runs.
import io.airlift.concurrent.DynamicSizeBoundQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDynamicSizeBoundQueueSizeTest {
    // maxSize 3; an element weighs its own value.
    private val q = DynamicSizeBoundQueue<Int>(3, IntSize())

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun size(): Long = q.size

    // One element of size 2 in the queue; two threads offer another element of size 2.
    // Sequentially exactly one offer succeeds and size() returns 4; the documented bound is 3 + 2 = 5.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingDynamicSizeBoundQueueSizeTest::offer, 2) }
                parallel {
                    thread {
                        actor(FindingDynamicSizeBoundQueueSizeTest::offer, 2)
                        actor(FindingDynamicSizeBoundQueueSizeTest::size)
                    }
                    thread { actor(FindingDynamicSizeBoundQueueSizeTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the classes once, outside the model checker.
        init {
            val w = DynamicSizeBoundQueue<Int>(3, IntSize())
            check(w.offer(2) && w.offer(2) && !w.offer(2))
            check(w.poll() == 2 && w.poll() == 2 && w.poll() == null && w.size == 0L)
        }
    }
}

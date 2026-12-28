// airlift concurrent 305 — DynamicSizeBoundQueue: "the queue will only block new elements if the total size has
// already been reached or exceeded" (DynamicSizeBoundQueue.java:42-45). poll() removes the element from the
// ConcurrentLinkedQueue first and subtracts its size from the counter afterwards (lines 217-227).
import io.airlift.concurrent.DynamicSizeBoundQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDynamicSizeBoundQueueOfferAfterPollTest {
    // maxSize 2; an element weighs its own value.
    private val q = DynamicSizeBoundQueue<Int>(2, IntSize())

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    // A full queue (one element of size 2). Thread 1 polls it; thread 2 polls and then offers.
    // Sequentially, if thread 2's poll finds the queue empty, thread 1's poll came first and the offer must succeed.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingDynamicSizeBoundQueueOfferAfterPollTest::offer, 2) }
                parallel {
                    thread { actor(FindingDynamicSizeBoundQueueOfferAfterPollTest::poll) }
                    thread {
                        actor(FindingDynamicSizeBoundQueueOfferAfterPollTest::poll)
                        actor(FindingDynamicSizeBoundQueueOfferAfterPollTest::offer, 2)
                    }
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
            val w = DynamicSizeBoundQueue<Int>(2, IntSize())
            check(w.offer(2) && !w.offer(2))
            check(w.poll() == 2 && w.poll() == null && w.offer(2))
        }
    }
}

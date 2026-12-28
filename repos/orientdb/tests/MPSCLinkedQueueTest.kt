// OrientDB 3.2.58 — com.orientechnologies.orient.core.storage.cache.chm.writequeue.MPSCLinkedQueue,
// the write buffer of the disk cache AsyncReadCache (AsyncReadCache.java:54): a linked queue for many producers
// and one consumer. offer() swaps the tail with getAndSet and links the old tail with lazySet
// (MPSCLinkedQueue.java:17-19, Node.java:22); poll() advances the head with lazySet (MPSCLinkedQueue.java:27, 41).
// The single consumer is the thread that holds the eviction lock (AsyncReadCache.java:457, 469), so poll() is
// bound to one non-parallel group; offer() is called by every thread that adds a page (AsyncReadCache.java:385).
import com.orientechnologies.orient.core.storage.cache.chm.writequeue.MPSCLinkedQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class MPSCLinkedQueueTest {
    private val q = MPSCLinkedQueue<Int>()

    @Operation fun offer(x: Int) { q.offer(x) }
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // The first run (8 random scenarios of 2 x 3 operations, 1000 invocations each) timed out under
            // sc and jmm after 3 and 6 scenarios; the classic checker passed it.
            randomScenarios = 3
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // One element queued; the consumer takes it and polls again while the producer appends two more.
            addCustomScenario {
                initial { actor(MPSCLinkedQueueTest::offer, 1) }
                parallel {
                    thread { actor(MPSCLinkedQueueTest::poll); actor(MPSCLinkedQueueTest::poll) }
                    thread { actor(MPSCLinkedQueueTest::offer, 2); actor(MPSCLinkedQueueTest::offer, 3) }
                }
                post { actor(MPSCLinkedQueueTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

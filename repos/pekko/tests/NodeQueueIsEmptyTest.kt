// pekko-actor_2.13 2.0.0 — AbstractNodeQueue.isEmpty() "can be used from any thread" and is
// `tailHandle.getAcquire(this) == get()` (AbstractNodeQueue.java:115-117; Akka 2.8.8 read the tail with
// getObjectVolatile). The tail is the one field of the queue that the consumer writes with a release write
// (`tailHandle.setRelease`, line 184) and that other threads read. With the producer's exchange of the head this
// is the store-buffering shape:
//   consumer: release-write tail (poll), then volatile-read head (next poll)
//   producer: exchange head (add), then acquire-read tail and volatile-read head (isEmpty)
// The Javadoc promises only "true if queue was empty at some point in the past" (line 113); the tests below check
// the stronger property that isEmpty() is linearizable.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

/** All outcomes of the store-buffering scenario. */
class NodeQueueIsEmptyLitmusTest {
    // (first poll, second poll, isEmpty after add(3), poll after both threads)
    private val allowed = setOf("2,3,true,null", "2,3,false,null", "2,null,false,3")

    private fun outcomes(model: Model): Exploration<String> {
        // Load and initialise the classes once, outside the model checker.
        IntNodeQueue().let { it.add(0); it.isEmpty(); it.poll() }
        val e = explore(model, invocations = 10_000) {
            val q = IntNodeQueue()
            q.add(2)
            var first: Int? = null
            var second: Int? = null
            var empty = false
            val consumer = thread { first = q.poll(); second = q.poll() }
            val producer = thread { q.add(3); empty = q.isEmpty() }
            consumer.join(); producer.join()
            val last: Int? = q.poll()
            "$first,$second,$empty,$last"
        }
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue(e.exceptions.isEmpty())
        return e
    }

    private fun verify(model: Model) {
        val unexpected = outcomes(model).distinctValues - allowed
        assertTrue("outcomes that no sequential order explains: $unexpected", unexpected.isEmpty())
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

/** The same operations as a linearizability test: random scenarios plus the store-buffering one. */
class PekkoNodeQueueIsEmptyTest {
    private val q = IntNodeQueue()

    @Operation fun add(x: Int) = q.add(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation fun isEmpty(): Boolean = q.isEmpty()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(PekkoNodeQueueIsEmptyTest::add, 2) }
                parallel {
                    thread { actor(PekkoNodeQueueIsEmptyTest::poll); actor(PekkoNodeQueueIsEmptyTest::poll) }
                    thread { actor(PekkoNodeQueueIsEmptyTest::add, 3); actor(PekkoNodeQueueIsEmptyTest::isEmpty) }
                }
                post { actor(PekkoNodeQueueIsEmptyTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

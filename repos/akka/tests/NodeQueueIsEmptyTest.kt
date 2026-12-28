// akka-actor 2.8.8 — AbstractNodeQueue.isEmpty() "can be used from any thread" and is
// `getObjectVolatile(tail) == get()` (AbstractNodeQueue.java:103-105). The tail is the one field of the queue
// that the consumer writes with putOrderedObject (a release write, line 169) and that other threads read.
// With the producer's exchange of the head this is the store-buffering shape:
//   consumer: release-write tail, then volatile-read head (next poll)
//   producer: exchange head (add), then volatile-read tail (isEmpty)
// The Javadoc promises only "true if queue was empty at some point in the past"; the tests below check the
// stronger property that isEmpty() is linearizable.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

/** All outcomes of the store-buffering scenario. */
class NodeQueueIsEmptyLitmusTest {
    // (first poll, second poll, isEmpty after add(2), poll after both threads)
    private val allowed = setOf("1,2,true,null", "1,2,false,null", "1,null,false,2")

    private fun outcomes(model: Model): Exploration<String> {
        // Load and initialise the classes once, outside the model checker.
        IntNodeQueue().let { it.add(0); it.isEmpty(); it.poll() }
        val e = explore(model, invocations = 10_000) {
            val q = IntNodeQueue()
            q.add(1)
            var first: Int? = null
            var second: Int? = null
            var empty = false
            val consumer = thread { first = q.poll(); second = q.poll() }
            val producer = thread { q.add(2); empty = q.isEmpty() }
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
class AkkaNodeQueueIsEmptyTest {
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
                initial { actor(AkkaNodeQueueIsEmptyTest::add, 1) }
                parallel {
                    thread { actor(AkkaNodeQueueIsEmptyTest::poll); actor(AkkaNodeQueueIsEmptyTest::poll) }
                    thread { actor(AkkaNodeQueueIsEmptyTest::add, 2); actor(AkkaNodeQueueIsEmptyTest::isEmpty) }
                }
                post { actor(AkkaNodeQueueIsEmptyTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

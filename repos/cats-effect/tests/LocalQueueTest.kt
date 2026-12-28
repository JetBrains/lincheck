// cats-effect 3.7.1 — cats.effect.unsafe.LocalQueue, the work-stealing queue of a WorkerThread:
// "Fixed length, FIFO, single producer, multiple consumer, lock-free, circular buffer queue".
// The owner publishes the tail with lazySet (a release write) after a plain store into the buffer;
// stealers read the tail with a volatile load, claim elements with a CAS on the packed head and then read
// the buffer slots with plain loads.
//
// The test lives in the library's package because LocalQueue extends package-private Java classes.
// Tracing is switched off (-Dcats.effect.tracing.mode=none, a supported setting): with tracing on,
// dequeue/stealInto store the fiber into a WorkerThread, which cannot be created without a running pool.
package cats.effect.unsafe

import cehunt.Problems
import cehunt.guardedThread
import cehunt.litmus
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** A stand-in for a fiber: the queue only stores and hands out Runnable references. */
class TestFiber(@JvmField val id: Int) : Runnable {
    override fun run() {}
}

fun idOf(fiber: Runnable?): String = if (fiber == null) "" else (fiber as TestFiber).id.toString()

/** What a stealing worker does: steal into its own queue, run the returned fiber, then run its own queue. */
fun stealAll(source: LocalQueue, own: LocalQueue): String {
    var stolen = idOf(source.stealInto(own, null))
    while (true) {
        val next = own.dequeue(null) ?: break
        stolen += idOf(next)
    }
    return stolen
}

/**
 * Three fibers; the owner dequeues twice while two other workers steal ("multiple consumer").
 * A second stealer gives up while a steal is in progress, so this is not a linearizability check:
 * the outcome lists who obtained which fiber, and every fiber must be obtained exactly once.
 */
fun ownerAndTwoStealers(): String {
    val error = AtomicReference<String?>()
    val queue = LocalQueue()
    val ownA = LocalQueue()
    val ownB = LocalQueue()
    queue.enqueue(TestFiber(1), null, null)
    queue.enqueue(TestFiber(2), null, null)
    queue.enqueue(TestFiber(3), null, null)
    var owner = ""
    var a = ""
    var b = ""
    val t0 = guardedThread(error) { owner = idOf(queue.dequeue(null)) + idOf(queue.dequeue(null)) }
    val t1 = guardedThread(error) { a = stealAll(queue, ownA) }
    val t2 = guardedThread(error) { b = stealAll(queue, ownB) }
    t0.join(); t1.join(); t2.join()
    var rest = ""
    while (true) {
        val next = queue.dequeue(null) ?: break
        rest += idOf(next)
    }
    val err = error.get()
    return if (err != null) "ERROR $err" else "owner=$owner a=$a b=$b rest=$rest"
}

fun eachFiberOnce(outcome: String): Boolean =
    !outcome.startsWith("ERROR") &&
        outcome.count { it == '1' } == 1 && outcome.count { it == '2' } == 1 && outcome.count { it == '3' } == 1

class LocalQueueTest {
    companion object {
        init {
            System.setProperty("cats.effect.tracing.mode", "none")
        }
    }

    private val queue = LocalQueue()        // owned by the "owner" thread
    private val stealerQueue = LocalQueue() // the local queue of the stealing worker

    // "Can only be correctly called by the owner WorkerThread."
    @Operation(nonParallelGroup = "owner")
    fun enqueue(x: Int) = queue.enqueue(TestFiber(x), null, null)

    @Operation(nonParallelGroup = "owner")
    fun dequeue(): Int? = (queue.dequeue(null) as TestFiber?)?.id

    // "Can only be correctly called by a concurrent WorkerThread which owns dst."
    // Steals half of the fibers (rounded up); returns them in queue order.
    @Operation(nonParallelGroup = "stealer")
    fun steal(): String = stealAll(queue, stealerQueue)

    // Called by other workers through WorkStealingThreadPool.notifyIfWorkPending.
    @Operation(nonParallelGroup = "stealer")
    fun isEmpty(): Boolean = queue.isEmpty()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(LocalQueueTest::enqueue, 1); actor(LocalQueueTest::enqueue, 2) }
                parallel {
                    thread { actor(LocalQueueTest::dequeue); actor(LocalQueueTest::enqueue, 3); actor(LocalQueueTest::dequeue) }
                    thread { actor(LocalQueueTest::steal); actor(LocalQueueTest::isEmpty) }
                }
                post { actor(LocalQueueTest::dequeue) }
            }
            addCustomScenario {
                initial { actor(LocalQueueTest::enqueue, 1); actor(LocalQueueTest::enqueue, 2); actor(LocalQueueTest::enqueue, 3) }
                parallel {
                    thread { actor(LocalQueueTest::dequeue); actor(LocalQueueTest::dequeue) }
                    thread { actor(LocalQueueTest::steal); actor(LocalQueueTest::steal) }
                }
                post { actor(LocalQueueTest::dequeue) }
            }
        }
    }

    private fun twoStealers(model: Model) {
        val problems = Problems()
        litmus("ownerAndTwoStealers", model, problems, 10_000, { ownerAndTwoStealers() }, { eachFiberOnce(it) })
        problems.failIfAny()
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    @Test fun sc() {
        options().model(Model.SC).checkOrFail(this::class.java)
        println("HUNT_PART linearizability SC passed")
        twoStealers(Model.SC)
    }

    @Test fun jmm() {
        options().model(Model.JMM).checkOrFail(this::class.java)
        println("HUNT_PART linearizability JMM passed")
        twoStealers(Model.JMM)
    }
}

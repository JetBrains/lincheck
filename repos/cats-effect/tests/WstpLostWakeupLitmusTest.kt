// cats-effect 3.7.1 — the wake-up protocol of cats.effect.unsafe.WorkStealingThreadPool around LocalQueue.
//
// A worker that schedules a fiber on its own LocalQueue publishes the new tail with lazySet and then asks
// the pool whether a parked worker must be woken; the pool says no while another worker is still searching
// for work. A searching worker that finds nothing leaves the searching state and, if it was the last one
// searching, looks at every local queue once more before it parks. One of the two must see the other.
//
// WorkStealingThreadPool cannot be created without starting its worker threads, so the two pool steps are
// written out here with the library's own constants on an AtomicInteger that stands for the private
// `WorkStealingThreadPool.state`; the queue is the real LocalQueue and its real enqueue/nonEmpty:
//
//   submitter                                              parking worker (last one searching)
//   WorkerThread.schedule         (WorkerThread.scala:146)
//     queue.enqueue(fiber, ..)      -> Tail.updater.lazySet(this, newTl)   (LocalQueue.scala:222)
//     pool.notifyParked(rnd)
//       notifyShouldWakeup()        -> state.get()                         (WorkStealingThreadPool.scala:361)
//                                                          pool.transitionWorkerToParkedWhenSearching()
//                                                            state.getAndAdd(-DeltaSearching)        (WSTP.scala:446)
//                                                          pool.notifyIfWorkPending(rnd)             (WorkerThread.scala:472)
//                                                            localQueues(i).nonEmpty()               (WSTP.scala:377)
//                                                              Head.updater.get, Tail.updater.get    (LocalQueue.scala:719-720)
package cats.effect.unsafe

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

const val LOST_WAKEUP = "notified=false pending=false"

fun wakeupProgram(): String {
    val threadCount = 2
    val queue = LocalQueue() // the local queue of the submitting worker
    // WorkStealingThreadPool.state: both workers unparked, one of them (the one about to park) searching.
    val state = AtomicInteger((threadCount shl WorkStealingThreadPoolConstants.UnparkShift) or 1)
    val fiber = TestFiber(1)
    var notified = false
    var pending = false
    val submitter = kotlin.concurrent.thread {
        queue.enqueue(fiber, null, null)
        val st = state.get()
        notified = (st and WorkStealingThreadPoolConstants.SearchMask) == 0 &&
            ((st and WorkStealingThreadPoolConstants.UnparkMask) ushr WorkStealingThreadPoolConstants.UnparkShift) < threadCount
    }
    val parker = kotlin.concurrent.thread {
        val prev = state.getAndAdd(-WorkStealingThreadPoolConstants.DeltaSearching)
        if ((prev and WorkStealingThreadPoolConstants.SearchMask) == 1) {
            pending = queue.nonEmpty()
        }
    }
    submitter.join(); parker.join()
    return "notified=$notified pending=$pending"
}

class WstpLostWakeupLitmusTest {
    companion object {
        init {
            System.setProperty("cats.effect.tracing.mode", "none")
        }
    }

    private fun verify(model: Model) {
        val e = explore(model) { wakeupProgram() }
        println("== wakeupProgram under $model")
        println(e)
        println(e.stats)
        if (LOST_WAKEUP in e.distinctValues) {
            val g = explore(model, stopOnException = true) {
                val outcome = wakeupProgram()
                check(outcome != LOST_WAKEUP) { "lost wakeup: $outcome" }
                outcome
            }
            println("== wakeupProgram under $model: first execution with the lost wakeup")
            println(g)
        }
        println("HUNT_PART wakeupProgram $model outcomes=${e.distinctValues.sorted()} exhausted=${e.exhausted}")
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.exhausted) { "not exhausted" }
        check(LOST_WAKEUP !in e.distinctValues) {
            "lost wakeup: the submitter did not notify and the parking worker did not see the fiber"
        }
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** Real threads, no model checker (thread start-up dominates: this is not a hardware reproducer). */
    @Test fun classic() {
        val outcomes = HashMap<String, Int>()
        repeat(5_000) {
            val outcome = wakeupProgram()
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
        }
        println("== wakeupProgram on real threads: $outcomes")
        check(LOST_WAKEUP !in outcomes) { "lost wakeup on real threads" }
    }
}

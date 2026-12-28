// cats-effect 3.7.1 — control experiment for WstpLostWakeupLitmusTest (candidate F1).
//
// The same program with one change on the submitter's side: the pool state is read with a read-modify-write
// (`state.getAndAdd(0)`) instead of `state.get()`. That is what tokio, the runtime the pool is ported from,
// does at this point (tokio 0.2.22, runtime/thread_pool/idle.rs, notify_should_wakeup:
// `State(self.state.fetch_add(0, SeqCst))`). With it the lost wakeup must disappear under the relaxed model;
// if it does, the outcome of WstpLostWakeupLitmusTest is due to `lazySet(tail)` followed by a plain volatile
// read, and not to anything else in LocalQueue or in the checker.
package cats.effect.unsafe

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

fun wakeupProgramWithRmw(): String {
    val threadCount = 2
    val queue = LocalQueue()
    val state = AtomicInteger((threadCount shl WorkStealingThreadPoolConstants.UnparkShift) or 1)
    val fiber = TestFiber(1)
    var notified = false
    var pending = false
    val submitter = kotlin.concurrent.thread {
        queue.enqueue(fiber, null, null)
        val st = state.getAndAdd(0) // the only difference from wakeupProgram()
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

class WstpWakeupRmwControlLitmusTest {
    companion object {
        init {
            System.setProperty("cats.effect.tracing.mode", "none")
        }
    }

    private fun verify(model: Model) {
        val e = explore(model) { wakeupProgramWithRmw() }
        println("== wakeupProgramWithRmw under $model")
        println(e)
        println(e.stats)
        println("HUNT_PART wakeupProgramWithRmw $model outcomes=${e.distinctValues.sorted()} exhausted=${e.exhausted}")
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.exhausted) { "not exhausted" }
        check(LOST_WAKEUP !in e.distinctValues) { "lost wakeup although the submitter reads the state with a read-modify-write" }
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** Real threads, no model checker. */
    @Test fun classic() {
        val outcomes = HashMap<String, Int>()
        repeat(5_000) {
            val outcome = wakeupProgramWithRmw()
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
        }
        println("== wakeupProgramWithRmw on real threads: $outcomes")
        check(LOST_WAKEUP !in outcomes) { "lost wakeup on real threads" }
    }
}

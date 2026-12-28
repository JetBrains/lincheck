// cats-effect 3.7.1 — cats.effect.unsafe.TimerHeap, the per-worker timer queue behind IO.sleep.
// "In general, this heap is not threadsafe and modifications (insertion/removal) may only be performed on
//  its owner WorkerThread. The exception is that the callback value of nodes may be `null`ed by other
//  threads and published via data race. Other threads may traverse the heap with the `steal` method during
//  which they may `null` some callbacks. This is entirely subject to data races."
// On the JVM `heap`, `size`, the heap slots and Node.callback / Node.canceled are plain fields
// (@volatileNative is an annotation without effect there); only Node.triggerTime is final.
//
// What is checked: no thread fails, a timer that expired and was not cancelled is invoked at least once,
// a timer cancelled from another thread is invoked at most once, and the owner's bookkeeping ends empty.
// Getting a callback twice (owner and stealer both read it before either clears it) is allowed by design:
// getAndClear is not atomic, and the public Scheduler.sleep wraps the task in an AtomicBoolean
// ("run at most once", WorkStealingThreadPool.scala:692).
package cats.effect.unsafe

import cehunt.Problems
import cehunt.guardedThread
import cehunt.litmus
import cehunt.stress
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

typealias RightUnit = scala.util.Right<scala.runtime.`Nothing$`, scala.runtime.BoxedUnit>
typealias TimerFunction = scala.Function1<RightUnit, scala.runtime.BoxedUnit>

/** A timer callback that counts how often it is invoked. */
class TimerCallback : scala.runtime.AbstractFunction1<RightUnit, scala.runtime.BoxedUnit>() {
    @JvmField val calls = AtomicInteger()

    override fun apply(v1: RightUnit?): scala.runtime.BoxedUnit {
        calls.incrementAndGet()
        return scala.runtime.BoxedUnit.UNIT
    }

    override fun toString(): String = "TimerCallback"
}

/** WorkerThread.sleepImpl (WorkerThread.scala:202-220): insert, then run the expired root insert() handed back. */
fun ownerSleep(heap: TimerHeap, now: Long, delay: Long, callback: TimerCallback, unit: RightUnit): Runnable {
    val out = arrayOfNulls<TimerFunction>(1)
    val cancel = heap.insert(now, delay, callback, out)
    val expired = out[0]
    if (expired != null) expired.apply(unit)
    return cancel as Runnable
}

/** The owner's run loop (WorkerThread.scala:910-919): "Call all of our expired timers". */
fun ownerRunExpired(heap: TimerHeap, now: Long, unit: RightUnit) {
    while (true) {
        val callback = heap.pollFirstIfTriggered(now) ?: break
        callback.apply(unit)
    }
}

/**
 * The owner inserts two timers (trigger times 1 and 2) and then runs everything that expired at time 10;
 * another worker steals expired timers at time 10 (WorkStealingThreadPool.stealTimers) at the same time.
 */
fun stealVsOwner(): String {
    val error = AtomicReference<String?>()
    val heap = TimerHeap()
    val unit = RightUnit(scala.runtime.BoxedUnit.UNIT)
    val cb1 = TimerCallback()
    val cb2 = TimerCallback()
    val owner = guardedThread(error) {
        ownerSleep(heap, 0L, 1L, cb1, unit)
        ownerSleep(heap, 0L, 2L, cb2, unit)
        ownerRunExpired(heap, 10L, unit)
    }
    val stealer = guardedThread(error) {
        heap.steal(10L)
    }
    owner.join(); stealer.join()
    val err = error.get()
    return if (err != null) "ERROR $err"
    else "cb1=${cb1.calls.get()} cb2=${cb2.calls.get()} left=${heap.outstandingTimers()}"
}

/**
 * Two timers; the first one is cancelled from a thread that does not own the heap (Node.apply: null the
 * callback, set `canceled`, increment the counter) while the owner runs the expired timers and packs.
 */
fun cancelVsOwner(): String {
    val error = AtomicReference<String?>()
    val heap = TimerHeap()
    val unit = RightUnit(scala.runtime.BoxedUnit.UNIT)
    val cb1 = TimerCallback()
    val cb2 = TimerCallback()
    val cancel1 = ownerSleep(heap, 0L, 1L, cb1, unit)
    ownerSleep(heap, 0L, 2L, cb2, unit)
    val owner = guardedThread(error) {
        ownerRunExpired(heap, 10L, unit)
        heap.packIfNeeded()
    }
    val canceller = guardedThread(error) {
        cancel1.run()
    }
    owner.join(); canceller.join()
    val err = error.get()
    return if (err != null) "ERROR $err"
    else "cb1=${cb1.calls.get()} cb2=${cb2.calls.get()} left=${heap.outstandingTimers()}"
}

fun stealVsOwnerAllowed(o: String): Boolean =
    o == "cb1=1 cb2=1 left=0" || o == "cb1=2 cb2=1 left=0" || o == "cb1=1 cb2=2 left=0" || o == "cb1=2 cb2=2 left=0"

fun cancelVsOwnerAllowed(o: String): Boolean = o == "cb1=0 cb2=1 left=0" || o == "cb1=1 cb2=1 left=0"

class TimerHeapLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("stealVsOwner", model, problems, 20_000, { stealVsOwner() }, { stealVsOwnerAllowed(it) })
        litmus("cancelVsOwner", model, problems, 20_000, { cancelVsOwner() }, { cancelVsOwnerAllowed(it) })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** Real threads, no model checker. */
    @Test fun classic() {
        val problems = Problems()
        stress("stealVsOwner", problems, 2_000, { stealVsOwner() }, { stealVsOwnerAllowed(it) })
        stress("cancelVsOwner", problems, 2_000, { cancelVsOwner() }, { cancelVsOwnerAllowed(it) })
        problems.failIfAny()
    }
}

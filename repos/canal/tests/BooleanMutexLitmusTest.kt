// alibaba/canal 1.1.8 — BooleanMutex (canal.common), the AQS-based gate behind ServerRunningMonitor's
// waitForActive(), ClientRunningMonitor and the adapter's SyncSwitch: get() blocks while the state is false,
// set(true) wakes every waiter (BooleanMutex.java:11-28).
//
// State FALSE = 2, TRUE = 1 in the AQS state; tryAcquireShared admits when the state is TRUE (line 107);
// innerSetTrue CASes the state to TRUE and calls releaseShared (lines 130-141); innerSetFalse CASes it to FALSE
// (lines 143-153).
//
// Litmus (no lost wakeup): a waiter blocked in get() must return once the state ends true — after one set(true),
// after set(true), set(false), set(true), and with two waiters (the shared release must propagate).
import com.alibaba.otter.canal.common.utils.BooleanMutex
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Calls get() and counts itself through. */
class Waiter(private val m: BooleanMutex, private val passed: AtomicInteger) : Runnable {
    override fun run() { m.get(); passed.incrementAndGet() }
}

/** Sets the gate to each of [states] in turn. */
class Setter(private val m: BooleanMutex, private val states: BooleanArray) : Runnable {
    override fun run() { for (st in states) m.set(st) }
}

private fun runAll(vararg rs: Runnable) {
    val ts = arrayOfNulls<Thread>(rs.size)
    for (i in rs.indices) { ts[i] = Thread(rs[i]); ts[i]!!.start() }
    for (t in ts) t!!.join()
}

/** One waiter, one setter: returns the number of waiters that got through (expected 1). */
fun waiterAndSetter(): Int {
    val m = BooleanMutex(false)
    val passed = AtomicInteger()
    runAll(Waiter(m, passed), Setter(m, booleanArrayOf(true)))
    return passed.get()
}

/** One waiter, a setter that flips the gate true, false, true: expected 11 (1 waiter through, state true). */
fun waiterAndFlipper(): Int {
    val m = BooleanMutex(false)
    val passed = AtomicInteger()
    runAll(Waiter(m, passed), Setter(m, booleanArrayOf(true, false, true)))
    return passed.get() + (if (m.state()) 10 else 0)
}

/** Two waiters, one setter: both must get through (expected 2). */
fun twoWaiters(): Int {
    val m = BooleanMutex(false)
    val passed = AtomicInteger()
    runAll(Waiter(m, passed), Waiter(m, passed), Setter(m, booleanArrayOf(true)))
    return passed.get()
}

class BooleanMutexLitmusTest {
    private fun verify(label: String, e: Exploration<Int>, expected: Int) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.values.isNotEmpty() && e.distinctValues == setOf(expected)) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun all(model: Model) {
        verify("$model waiter+setter", explore(model, invocations = 3000) { waiterAndSetter() }, 1)
        verify("$model waiter+flipper", explore(model, invocations = 3000) { waiterAndFlipper() }, 11)
        verify("$model two waiters", explore(model, invocations = 2000) { twoWaiters() }, 2)
    }

    @Test fun sc() = all(Model.SC)
    @Test fun jmm() = all(Model.JMM)

    @Test fun classic() {
        Lincheck.runConcurrentTest(2000) { check(waiterAndSetter() == 1) }
        Lincheck.runConcurrentTest(2000) { check(waiterAndFlipper() == 11) }
        Lincheck.runConcurrentTest(1000) { check(twoWaiters() == 2) }
    }

    companion object {
        init {
            check(waiterAndSetter() == 1)
            check(waiterAndFlipper() == 11)
            check(twoWaiters() == 2)
        }
    }
}

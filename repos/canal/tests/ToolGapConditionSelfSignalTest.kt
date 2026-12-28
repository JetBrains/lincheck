// Verifier's reduction of the agent's G4 (FindingTimelineBarrierTest.jmm: "All unfinished threads are in livelock"
// for TimelineBarrier.await's `while (!isPermit) condition.await()` loop of the thread that has just called
// signalAll, while the thread it signalled is never scheduled again), and a probe for G5 (sc reports every
// execution of a terminating program inconsistent).
//
// Three two-thread programs; thread A is started first and waits, thread B wakes it:
//   condPingPong    — ReentrantLock + Condition. A: while (state != 1) await; state = 2; signalAll.
//                     B: state = 1; signalAll; while (state != 2) await.                       JVM: always 2
//   monitorPingPong — the same with synchronized / Object.wait / notifyAll.                     JVM: always 2
//   condNoWaitAfter — control: B sets state = 1, signals and returns without waiting.            JVM: always 2
// Every access to `state` is made under the lock, so sc and jmm must give the JVM result.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock

class CondBox {
    val lock = ReentrantLock()
    val cond: Condition = lock.newCondition()
    var state = 0
}

class CondWaiterA(private val b: CondBox) : Runnable {
    override fun run() {
        b.lock.lock()
        try {
            while (b.state != 1) b.cond.await()
            b.state = 2
            b.cond.signalAll()
        } finally {
            b.lock.unlock()
        }
    }
}

class CondWakerB(private val b: CondBox, private val waitAfter: Boolean) : Runnable {
    override fun run() {
        b.lock.lock()
        try {
            b.state = 1
            b.cond.signalAll()
            if (waitAfter) {
                while (b.state != 2) b.cond.await()
            }
        } finally {
            b.lock.unlock()
        }
    }
}

class MonitorBox {
    var state = 0
}

class MonitorWaiterA(private val b: MonitorBox) : Runnable {
    override fun run() {
        synchronized(b) {
            while (b.state != 1) (b as Object).wait()
            b.state = 2
            (b as Object).notifyAll()
        }
    }
}

class MonitorWakerB(private val b: MonitorBox) : Runnable {
    override fun run() {
        synchronized(b) {
            b.state = 1
            (b as Object).notifyAll()
            while (b.state != 2) (b as Object).wait()
        }
    }
}

fun condProgram(waitAfter: Boolean): Int {
    val box = CondBox()
    val a = Thread(CondWaiterA(box))
    val b = Thread(CondWakerB(box, waitAfter))
    a.start(); b.start()
    a.join(); b.join()
    box.lock.lock()
    try { return box.state } finally { box.lock.unlock() }
}

fun monitorProgram(): Int {
    val box = MonitorBox()
    val a = Thread(MonitorWaiterA(box))
    val b = Thread(MonitorWakerB(box))
    a.start(); b.start()
    a.join(); b.join()
    synchronized(box) { return box.state }
}

class ToolGapConditionSelfSignalTest {
    private fun exploreAll(model: Model): Boolean {
        val summary = StringBuilder("HUNT_SUMMARY model=$model")
        val p1 = report(summary, "condPingPong", 2, model, explore(model, invocations = 500) { condProgram(true) })
        val p2 = report(summary, "monitorPingPong", 2, model, explore(model, invocations = 500) { monitorProgram() })
        val p3 = report(summary, "condNoWaitAfter", 2, model, explore(model, invocations = 500) { condProgram(false) })
        println(summary)
        return p1 && p2 && p3
    }

    private fun report(summary: StringBuilder, name: String, expected: Int, model: Model, e: Exploration<Int>): Boolean {
        println("== $name under $model: $e")
        println(e.stats)
        val ok = e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(expected) && e.exhausted
        summary.append(" $name=${if (ok) "ok" else "BAD"}(completed=${e.values.size},exhausted=${e.exhausted},failure=${e.failure != null})")
        return ok
    }

    private fun classicAll() {
        Lincheck.runConcurrentTest(300) { check(condProgram(waitAfter = true) == 2) }
        println("== condPingPong under classic: passed (300 invocations)")
        Lincheck.runConcurrentTest(300) { check(monitorProgram() == 2) }
        println("== monitorPingPong under classic: passed (300 invocations)")
        Lincheck.runConcurrentTest(300) { check(condProgram(waitAfter = false) == 2) }
        println("== condNoWaitAfter under classic: passed (300 invocations)")
    }

    @Test fun classic() = classicAll()
    @Test fun sc() = check(exploreAll(Model.SC)) { "a program did not explore cleanly under sc" }
    @Test fun jmm() = check(exploreAll(Model.JMM)) { "a program did not explore cleanly under jmm" }

    /** The three checkers in one JVM (one script call): classic first, then sc, then jmm. */
    @Test fun all() {
        classicAll()
        val sc = exploreAll(Model.SC)
        val jmm = exploreAll(Model.JMM)
        check(sc && jmm) { "sc ok=$sc, jmm ok=$jmm" }
    }

    companion object {
        init {
            // The JVM result of each program with real threads, outside the checkers.
            repeat(200) {
                check(condProgram(true) == 2)
                check(monitorProgram() == 2)
                check(condProgram(false) == 2)
            }
            println("HUNT_JVM all three programs: 200 real-thread runs each with the expected result")
        }
    }
}

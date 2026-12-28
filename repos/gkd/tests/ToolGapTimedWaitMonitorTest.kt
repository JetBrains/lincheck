// Verifier's re-check of gkd's tool gap G1 (a timed Object.wait returns at once and keeps the monitor), with the agent's
// reproducer (ToolGapTimedWaitTest.kt: timedWaitHandoff) and two more programs, all in one JVM:
//
//   timedWaitHandoff(timed)  the agent's: waiter `while (!ready) lock.wait(1000)` in synchronized(lock), main sets
//                            ready and notifies under the lock. JVM: always 1. Control: untimed wait.
//   waitOnce(timed)          W: synchronized(lock) { b = x; lock.wait(50) once (control: while (x == 0) lock.wait());
//                            a = x }  M: synchronized(lock) { x = 1; notifyAll }. W starts first. Returns "b,a".
//                            "0,1" means M entered the monitor while W was waiting, which a JVM allows for both
//                            waits (and shows in real runs, below). If the timed wait never releases the monitor,
//                            no checker can produce "0,1" for it.
//   timedJoin                a trivial thread, joined with join(500); returns isAlive. JVM: false. The agent read in
//                            the code (ManagedStrategy.kt:750-755, ThreadTransformers.kt:126-185) that the join hook
//                            returns at once and the original join(500) then blocks the JVM thread while the joined
//                            thread waits for its turn; this measures it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class WaitOnceBox {
    @JvmField var x = 0
}

fun waitOnce(timed: Boolean): String {
    val lock = java.lang.Object()
    val box = WaitOnceBox()
    var before = -1
    var after = -1
    val w = Thread {
        synchronized(lock) {
            before = box.x
            if (timed) lock.wait(50) else while (box.x == 0) lock.wait()
            after = box.x
        }
    }
    val m = Thread {
        synchronized(lock) {
            box.x = 1
            lock.notifyAll()
        }
    }
    w.start()
    m.start()
    w.join()
    m.join()
    return "$before,$after"
}

fun timedJoin(): Boolean {
    val t = Thread { }
    t.start()
    t.join(500)
    return t.isAlive
}

class ToolGapTimedWaitMonitorTest {
    private fun classicCheck(name: String, invocations: Int, body: () -> Unit) {
        val start = System.nanoTime()
        val verdict = try {
            Lincheck.runConcurrentTest(invocations) { body() }
            "PASS"
        } catch (e: LincheckAssertionError) {
            "FAIL\n" + e.toString().lines().take(22).joinToString("\n")
        }
        println("== classic $name ($invocations invocations, ${(System.nanoTime() - start) / 1_000_000} ms): $verdict")
    }

    private fun <T> show(name: String, e: Exploration<T>) {
        println("== $name: exhausted=${e.exhausted} completed=${e.values.size + e.exceptions.size} " +
            "values=${e.values.groupingBy { it }.eachCount()} failure=${e.failure != null}")
        e.failure?.let { f -> println(f.lines().take(18).joinToString("\n")) }
    }

    @Test fun all() {
        classicCheck("handoff, untimed wait (control)", 200) { check(timedWaitHandoff(timed = false) == 1) }
        classicCheck("handoff, timed wait", 200) { check(timedWaitHandoff(timed = true) == 1) }
        // A checker that releases the monitor in wait finds "0,1" and fails these checks.
        classicCheck("waitOnce, untimed wait (control): looking for 0,1", 200) { check(waitOnce(false) != "0,1") }
        classicCheck("waitOnce, timed wait: looking for 0,1", 200) { check(waitOnce(true) != "0,1") }
        classicCheck("timedJoin: isAlive after join(500)", 3) { check(!timedJoin()) }
        for (model in listOf(Model.SC, Model.JMM)) {
            show("handoff, untimed wait (control) under $model", explore(model, invocations = 200) { timedWaitHandoff(false) })
            show("handoff, timed wait under $model", explore(model, invocations = 200) { timedWaitHandoff(true) })
            show("waitOnce, untimed wait (control) under $model", explore(model, invocations = 200) { waitOnce(false) })
            show("waitOnce, timed wait under $model", explore(model, invocations = 200) { waitOnce(true) })
        }
        val start = System.nanoTime()
        show("timedJoin under SC", explore(Model.SC, invocations = 3) { timedJoin() })
        println("   (${(System.nanoTime() - start) / 1_000_000} ms)")
    }

    companion object {
        init {
            // Real threads, outside the checkers.
            val outcomes = HashMap<String, Int>()
            repeat(100) {
                check(timedWaitHandoff(true) == 1 && timedWaitHandoff(false) == 1)
                outcomes.merge("untimed " + waitOnce(false), 1, Int::plus)
                outcomes.merge("timed " + waitOnce(true), 1, Int::plus)
            }
            var alive = 0
            repeat(20) { if (timedJoin()) alive++ }
            println("HUNT_JVM handoff: 100 real-thread runs of each variant returned 1; waitOnce outcomes $outcomes; " +
                "timedJoin isAlive in $alive of 20")
        }
    }
}

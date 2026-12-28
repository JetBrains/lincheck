// Verifier's reduction of G1 (ToolGapTimedWaitDeadlineTest): is it gkd's timed-wait gap
// (repos/gkd/tests/ToolGapTimedWaitTest.kt)? One waiter loops `while (!done) wait` inside synchronized(lock); the main
// thread sets `done` and calls notifyAll under the same lock, then joins the waiter. Three kinds of wait:
//   0: lock.wait()                         control, must pass;
//   1: lock.wait(1000)                     gkd's shape, no clock;
//   2: lock.wait(remaining ms) with a System.nanoTime() deadline one day away (G1's shape, master TaskContextImpl's
//      awaitListenerInvocationHandover).
// On a JVM every kind ends: wait releases the monitor, so the main thread gets in. If kind 1 fails like kind 2, the
// constant clock plays no part and G1 is gkd's defect: ManagedStrategy.wait returns at once for a timed wait
// ("if (withTimeout) return // timeouts occur instantly", lincheck-src ManagedStrategy.kt:1226) without releasing the
// modelled monitor, so the notifier stays blocked on MONITORENTER and the waiter spins into the loop bound.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DoneBox {
    var done = false   // guarded by the monitor of the lock
}

fun timedWaitHandoffKind(kind: Int): Boolean {
    val lock = java.lang.Object()
    val box = DoneBox()
    val waiter = Thread {
        synchronized(lock) {
            val deadline = System.nanoTime() + 86_400_000_000_000L
            while (!box.done) {
                if (kind == 0) lock.wait()
                else if (kind == 1) lock.wait(1_000L)
                else lock.wait(maxOf(1L, (deadline - System.nanoTime()) / 1_000_000L))
            }
        }
    }
    waiter.start()
    synchronized(lock) {
        box.done = true
        lock.notifyAll()
    }
    waiter.join()
    return box.done
}

class ToolGapTimedWaitMinTest {
    private val names = arrayOf("untimed wait() (control)", "wait(1000)", "wait(remaining) with a nanoTime deadline")

    private fun report(outcomes: List<Boolean>) {
        check(outcomes[0]) { "the untimed control failed: the run is not evidence" }
        val failed = (1..2).filter { !outcomes[it] }.map { names[it] }
        if (failed.isNotEmpty()) throw AssertionError("timed waits reported as failures: $failed")
    }

    @Test fun classic() {
        val outcomes = (0..2).map { kind ->
            try {
                Lincheck.runConcurrentTest(200) { check(timedWaitHandoffKind(kind)) }
                println("${names[kind]}: PASS")
                true
            } catch (e: Throwable) {
                println("${names[kind]}: FAIL\n${e.message}")
                false
            }
        }
        report(outcomes)
    }

    private fun checkModel(model: Model) {
        val outcomes = (0..2).map { kind ->
            val e = explore(model, invocations = 200) { timedWaitHandoffKind(kind) }
            println("${names[kind]}: $e")
            e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(true)
        }
        report(outcomes)
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

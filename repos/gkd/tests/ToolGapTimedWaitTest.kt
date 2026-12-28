// Tool gap: a timed Object.wait(timeout) is modelled as an immediate return that keeps the monitor.
//
// A waiter loops `while (!ready) lock.wait(timeout)` inside synchronized(lock); the main thread sets `ready` and
// notifies under the same lock. On a JVM, wait releases the monitor, so the main thread gets in and the waiter ends,
// with or without a timeout. In Lincheck (lincheck-libs/LINCHECK_COMMIT experimental build), MonitorTransformers replaces
// wait(J)V and wait(JI)V by Injections.waitWithTimeout, and ManagedStrategy.wait() starts with
// `if (withTimeout) return // timeouts occur instantly` (shared by the classic and the experimental strategies):
// the waiter keeps the modelled monitor and spins, and the main thread can never take the lock.
// The untimed variant (Object.wait()) is the control and must pass.
// Found with gkd's FileLogWriter.flush() (TimeUnit.timedWait inside synchronized, FileLogWriter.kt:160).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ReadyFlag {
    @Volatile var ready = false
}

fun timedWaitHandoff(timed: Boolean): Int {
    val lock = java.lang.Object()
    val flag = ReadyFlag()
    val waiter = Thread {
        synchronized(lock) {
            while (!flag.ready) {
                if (timed) lock.wait(1_000) else lock.wait()
            }
        }
    }
    waiter.start()
    synchronized(lock) {
        flag.ready = true
        lock.notifyAll()
    }
    waiter.join()
    return 1
}

class ToolGapTimedWaitTest {
    @Test fun classic() {
        Lincheck.runConcurrentTest(200) { check(timedWaitHandoff(timed = false) == 1) }
        println("untimed wait (control): PASS")
        Lincheck.runConcurrentTest(200) { check(timedWaitHandoff(timed = true) == 1) }
        println("timed wait: PASS")
    }

    private fun checkModel(model: Model) {
        val control = explore(model, invocations = 200) { timedWaitHandoff(timed = false) }
        println("untimed wait (control): $control")
        check(control.failure == null && control.exceptions.isEmpty() && control.distinctValues == setOf(1)) {
            "control failed, see above"
        }
        val timed = explore(model, invocations = 200) { timedWaitHandoff(timed = true) }
        println("timed wait: $timed")
        check(timed.failure == null && timed.exceptions.isEmpty() && timed.distinctValues == setOf(1)) {
            "timed wait: failure, see above"
        }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

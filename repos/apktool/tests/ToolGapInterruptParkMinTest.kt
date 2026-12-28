// Verifier's reduction of ToolGapInterruptParkedTest: under sc/jmm, Thread.interrupt() does not wake a thread
// that is already blocked, neither in LockSupport.park() nor in Condition.await().
// Three programs, each with a CountDownLatch handshake so that the child is blocked when the main thread acts:
//   parkInterrupt — the child parks until interrupted; the main thread interrupts and joins it   (JVM: always 1)
//   parkUnpark    — control: the same child, woken by a flag and LockSupport.unpark instead       (JVM: always 1)
//   awaitInterrupt — the child waits on a ReentrantLock Condition until interrupted                (JVM: always 2)
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock

class ParkUntilWoken(private val ready: CountDownLatch, private val stop: AtomicBoolean) : Runnable {
    override fun run() {
        ready.countDown()
        while (!stop.get() && !Thread.currentThread().isInterrupted) LockSupport.park()
    }
}

class AwaitUntilInterrupted(private val ready: CountDownLatch, private val out: IntArray) : Runnable {
    override fun run() {
        val lock = ReentrantLock()
        val cond = lock.newCondition()
        lock.lock()
        try {
            ready.countDown()
            try {
                while (true) cond.await()
            } catch (e: InterruptedException) {
                out[0] = 2
            }
        } finally {
            lock.unlock()
        }
    }
}

fun parkThenWake(byInterrupt: Boolean): Int {
    val ready = CountDownLatch(1)
    val stop = AtomicBoolean(false)
    val t = Thread(ParkUntilWoken(ready, stop))
    t.start()
    ready.await()
    if (byInterrupt) {
        t.interrupt()
    } else {
        stop.set(true)
        LockSupport.unpark(t)
    }
    t.join()
    return 1
}

fun awaitThenInterrupt(): Int {
    val ready = CountDownLatch(1)
    val out = IntArray(1)
    val t = Thread(AwaitUntilInterrupted(ready, out))
    t.start()
    ready.await()
    t.interrupt()
    t.join()
    return out[0]
}

class ToolGapInterruptParkMinTest {
    private fun exploreAll(model: Model) {
        val pi = explore(model, invocations = 200) { parkThenWake(byInterrupt = true) }
        println("== parkInterrupt under $model: $pi")
        val pu = explore(model, invocations = 200) { parkThenWake(byInterrupt = false) }
        println("== parkUnpark under $model: $pu")
        val ai = explore(model, invocations = 200) { awaitThenInterrupt() }
        println("== awaitInterrupt under $model: $ai")
        val ok = { e: Exploration<Int>, v: Int -> e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(v) }
        println("HUNT_SUMMARY parkInterrupt=${ok(pi, 1)} parkUnpark=${ok(pu, 1)} awaitInterrupt=${ok(ai, 2)}")
        check(ok(pi, 1) && ok(pu, 1) && ok(ai, 2)) { "a program did not finish with its JVM result under $model" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(200) { check(parkThenWake(byInterrupt = true) == 1) }
        println("== parkInterrupt under classic: passed")
        Lincheck.runConcurrentTest(200) { check(parkThenWake(byInterrupt = false) == 1) }
        println("== parkUnpark under classic: passed")
        Lincheck.runConcurrentTest(200) { check(awaitThenInterrupt() == 2) }
        println("== awaitInterrupt under classic: passed")
    }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)
}

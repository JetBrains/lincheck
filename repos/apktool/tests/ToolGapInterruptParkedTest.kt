// Tool gap met with BackgroundWorkerLitmusTest: under sc/jmm, Thread.interrupt() does not wake a thread that is
// already parked, so a JDK thread pool shut down with shutdownNow() (its idle workers wait in
// LinkedBlockingQueue.take()) ends every explored execution with "All unfinished threads are in deadlock";
// classic hung on the same program (TIMEOUT, no report).
// Two ten-line programs shaped like the pool: the child signals the main thread through a CountDownLatch and then
// blocks (LinkedBlockingQueue.take(), or LockSupport.park() until interrupted); the main thread waits for the
// signal, interrupts the child and joins it. On a JVM both always finish (the first program returns 2, the second 1).
// The latch matters: without it the only explored execution interrupts the child before it blocks.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.locks.LockSupport

class SignalThenTake(private val ready: CountDownLatch, private val out: IntArray) : Runnable {
    override fun run() {
        val q = LinkedBlockingQueue<Int>()
        ready.countDown()
        try { q.take(); out[0] = 1 } catch (e: InterruptedException) { out[0] = 2 }
    }
}

class SignalThenPark(private val ready: CountDownLatch) : Runnable {
    override fun run() {
        ready.countDown()
        while (!Thread.currentThread().isInterrupted) LockSupport.park()
    }
}

/** Interrupts a thread blocked in take() and joins it: always 2 (take() threw InterruptedException). */
fun interruptTaker(): Int {
    val ready = CountDownLatch(1)
    val out = IntArray(1)
    val t = Thread(SignalThenTake(ready, out))
    t.start()
    ready.await()
    t.interrupt()
    t.join()
    return out[0]
}

/** Interrupts a thread parked in LockSupport.park() and joins it: always 1. */
fun interruptParker(): Int {
    val ready = CountDownLatch(1)
    val t = Thread(SignalThenPark(ready))
    t.start()
    ready.await()
    t.interrupt()
    t.join()
    return 1
}

class ToolGapInterruptParkedTest {
    private fun exploreAll(model: Model) {
        val t = explore(model, invocations = 500) { interruptTaker() }
        println("== take() under $model: $t")
        println(t.stats)
        val p = explore(model, invocations = 500) { interruptParker() }
        println("== park() under $model: $p")
        println(p.stats)
        check(t.failure == null && t.exceptions.isEmpty() && t.distinctValues == setOf(2)) { "take() under $model" }
        check(p.failure == null && p.exceptions.isEmpty() && p.distinctValues == setOf(1)) { "park() under $model" }
    }

    // take() first: it is the case of the thread pool's idle workers.
    @Test fun classic() {
        Lincheck.runConcurrentTest(500) { check(interruptTaker() == 2) }
        println("== take() under classic: passed")
        Lincheck.runConcurrentTest(500) { check(interruptParker() == 1) }
        println("== park() under classic: passed")
    }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)
}

// Tomcat 11.0.29 — org.apache.tomcat.util.threads.LimitLatch: the lost wake-up of LimitLatchTwoAcquirersTest
// replayed with real threads on the real JVM (no Lincheck, no instrumentation).
//
// The interleaving needs one thread (W) to pause between `count.incrementAndGet()` (LimitLatch.java:46) and
// `count.decrementAndGet()` (LimitLatch.java:52). LimitLatch itself offers a hook exactly there: with debug
// logging enabled it calls `log.debug(...)` (LimitLatch.java:48-49) inside that window. A java.util.logging
// handler holds W in its third failing attempt - the last one before it enqueues itself - while
//   1. the main thread returns the only share with countDown() (nobody is queued, so nobody is woken),
//   2. thread X calls countUpOrAwait(), fails every attempt because of W's pending increment, and parks,
// and then lets W continue: W takes its increment back, enqueues itself behind X and parks as well.
//
// Expected end state: count == 0, limit == 1, no share is held, X and W both parked in the latch.
// The test PASSES when that state is reached (it asserts the bug) and prints what it observed.
import org.apache.tomcat.util.threads.LimitLatch
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class LimitLatchRealThreadsTest {

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for: $what" }
            Thread.sleep(10)
        }
    }

    @Test fun lostWakeupReproduces() {
        val latch = LimitLatch(1)
        // The java.util.logging logger behind LimitLatch's juli Log (DirectJDKLog wraps Logger.getLogger(name)).
        val jul = Logger.getLogger(LimitLatch::class.java.name)
        val w = AtomicReference<Thread>()
        val wInWindow = CountDownLatch(1)
        val resumeW = CountDownLatch(1)
        val handler = object : Handler() {
            private var failedAttemptsOfW = 0 // touched by thread W only
            override fun publish(record: LogRecord) {
                if (Thread.currentThread() === w.get() && ++failedAttemptsOfW == 3) {
                    wInWindow.countDown()
                    resumeW.await()
                }
            }
            override fun flush() {}
            override fun close() {}
        }
        jul.useParentHandlers = false
        jul.addHandler(handler)
        jul.level = Level.FINE // debug on, trace off

        val wAcquired = AtomicBoolean()
        val xAcquired = AtomicBoolean()
        try {
            latch.countUpOrAwait() // the main thread holds the only share
            check(latch.count == 1L && !latch.hasQueuedThreads())

            val wThread = Thread(Runnable { latch.countUpOrAwait(); wAcquired.set(true) }, "W")
            wThread.isDaemon = true
            w.set(wThread)
            wThread.start()
            check(wInWindow.await(20, TimeUnit.SECONDS)) { "W did not reach its third failing attempt" }
            val countInWindow = latch.count // W's increment is pending: limit + 1

            val countAfterRelease = latch.countDown() // the share is returned ...
            val queuedAtRelease = latch.hasQueuedThreads() // ... and nobody was queued to be woken

            val xThread = Thread(Runnable { latch.countUpOrAwait(); xAcquired.set(true) }, "X")
            xThread.isDaemon = true
            xThread.start()
            awaitTrue("X parked in the latch") {
                latch.queuedThreads.contains(xThread) && xThread.state == Thread.State.WAITING
            }
            val xAcquiredBeforeWContinues = xAcquired.get()

            resumeW.countDown() // W takes its increment back and enqueues itself
            awaitTrue("W parked in the latch") {
                latch.queuedThreads.contains(wThread) && wThread.state == Thread.State.WAITING
            }
            xThread.join(2000) // nothing is left that could wake either thread
            wThread.join(100)

            val count = latch.count
            val limit = latch.limit
            val queued = latch.queuedThreads.map { it.name }.sorted()
            val stuck = xThread.isAlive && wThread.isAlive && !xAcquired.get() && !wAcquired.get() &&
                xThread.state == Thread.State.WAITING && wThread.state == Thread.State.WAITING
            println(
                "LIMITLATCH_REAL_THREADS countInWindow=$countInWindow countAfterRelease=$countAfterRelease " +
                    "queuedAtRelease=$queuedAtRelease xAcquiredBeforeWContinues=$xAcquiredBeforeWContinues " +
                    "count=$count limit=$limit queued=$queued xState=${xThread.state} wState=${wThread.state} " +
                    "xAcquired=${xAcquired.get()} wAcquired=${wAcquired.get()} stuck=$stuck"
            )

            // Clean up: releaseAll() makes the limit ignored and wakes the queue.
            latch.releaseAll()
            xThread.join(5000)
            wThread.join(5000)
            println("LIMITLATCH_REAL_THREADS afterReleaseAll xAlive=${xThread.isAlive} wAlive=${wThread.isAlive}")

            check(countInWindow == 2L) { "expected the pending increment to show as count 2, was $countInWindow" }
            check(!queuedAtRelease) { "a thread was queued when the share was returned" }
            check(stuck && count == 0L && limit == 1L) {
                "lost wake-up not reproduced: count=$count limit=$limit queued=$queued stuck=$stuck"
            }
        } finally {
            resumeW.countDown()
            jul.removeHandler(handler)
            jul.level = null
            jul.useParentHandlers = true
        }
    }
}

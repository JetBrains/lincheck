// concurrency-limits 0.5.4 — verifier's real-thread check of F1 (no Lincheck).
// LifoBlockingLimiter over a SimpleLimiter of limit 1. The delegate is wrapped in GatedLimiter, which only *delays the
// return* of one rejection until the main thread has released the first token: the same schedule as a thread switch
// right after LifoBlockingLimiter.java:182 (the switch the classic checker found). Nothing else is changed.
// Scenario 1 (backlog timeout 500 ms): the release finds the backlog empty; the request then waits its full timeout and
//   is rejected, while the token is free (a fresh acquire succeeds at once).
// Scenario 2 (backlog timeout 5 s): same lost release; a third request takes the free token at once while the second
//   one waits; its release wakes the waiter (the next release repairs the state).
// The single test method asserts the contract of scenario 1 (the waiter gets the token), so FAIL = bug shown.
import com.netflix.concurrency.limits.Limiter
import com.netflix.concurrency.limits.limit.SettableLimit
import com.netflix.concurrency.limits.limiter.LifoBlockingLimiter
import com.netflix.concurrency.limits.limiter.SimpleLimiter
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Optional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class GatedLimiter(private val inner: Limiter<String>) : Limiter<String> {
    val armed = AtomicBoolean(false)
    val rejected = CountDownLatch(1)
    val released = CountDownLatch(1)
    @Volatile var passedGate = false

    override fun acquire(context: String): Optional<Limiter.Listener> {
        val r = inner.acquire(context)
        if (!r.isPresent && armed.compareAndSet(true, false)) {
            rejected.countDown()
            released.await(10, TimeUnit.SECONDS)
            passedGate = true
        }
        return r
    }
}

class VerifyLifoRealThreadsTest {
    private class Setup(timeoutMillis: Long) {
        val simple: SimpleLimiter<String> = SimpleLimiter.newBuilder().limit(SettableLimit.startingAt(1)).build<String>()
        val gate = GatedLimiter(simple)
        val limiter: LifoBlockingLimiter<String> =
            LifoBlockingLimiter.newBuilder(gate).backlogTimeoutMillis(timeoutMillis).build()
    }

    private class Waiter(private val limiter: Limiter<String>) : Thread("waiter") {
        @Volatile var got: Boolean? = null
        @Volatile var millis = -1L
        override fun run() {
            val t0 = System.nanoTime()
            val r = limiter.acquire("c")
            millis = (System.nanoTime() - t0) / 1_000_000
            got = r.isPresent
            r.ifPresent { it.onSuccess() }
        }
    }

    @Test fun realThreads() {
        // Scenario 1: lost release, then rejection at the timeout.
        val s1 = Setup(500)
        val first = s1.limiter.acquire("c").get()
        s1.gate.armed.set(true)
        val w1 = Waiter(s1.limiter).also { it.start() }
        check(s1.gate.rejected.await(10, TimeUnit.SECONDS)) { "waiter never reached the delegate" }
        first.onSuccess()                                  // returns the token; unblock() sees an empty backlog
        val inflightAfterRelease = s1.simple.inflight
        s1.gate.released.countDown()                       // the waiter now enters the backlog and waits
        w1.join(10_000)
        val freshOk = s1.limiter.acquire("c").let { r -> r.ifPresent { it.onSuccess() }; r.isPresent }
        println("SCENARIO1 timeout=500ms waiter.got=${w1.got} waiter.millis=${w1.millis} " +
            "delegate.inflight.afterRelease=$inflightAfterRelease freshAcquireAfterwards=$freshOk")

        // Scenario 2: lost release, then a third request takes the free token and its release wakes the waiter.
        val s2 = Setup(5_000)
        val first2 = s2.limiter.acquire("c").get()
        s2.gate.armed.set(true)
        val w2 = Waiter(s2.limiter).also { it.start() }
        check(s2.gate.rejected.await(10, TimeUnit.SECONDS)) { "waiter never reached the delegate" }
        first2.onSuccess()
        s2.gate.released.countDown()
        val deadline = System.nanoTime() + 2_000_000_000L
        while (!(s2.gate.passedGate && w2.state == Thread.State.TIMED_WAITING) && System.nanoTime() < deadline) {
            Thread.onSpinWait()
        }
        val waiterParked = w2.state == Thread.State.TIMED_WAITING
        val t0 = System.nanoTime()
        val third = s2.limiter.acquire("c")                // the free token: taken at once by a new request
        val thirdMillis = (System.nanoTime() - t0) / 1_000_000
        val thirdOk = third.isPresent
        third.ifPresent { it.onSuccess() }                 // this release finds the waiter and hands it a token
        w2.join(10_000)
        println("SCENARIO2 timeout=5000ms waiterParkedInBacklog=$waiterParked thirdRequest.got=$thirdOk " +
            "thirdRequest.millis=$thirdMillis waiter.got=${w2.got} waiter.millis=${w2.millis}")

        assertTrue("LifoBlockingLimiter: the waiting request was rejected after ${w1.millis} ms " +
            "(timeout 500 ms) although the only token had been released and was free " +
            "(fresh acquire afterwards: $freshOk)", w1.got == true)
    }
}

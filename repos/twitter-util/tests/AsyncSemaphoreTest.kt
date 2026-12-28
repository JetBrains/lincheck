// util-core 24.2.0 — com.twitter.concurrent.AsyncSemaphore (AsyncMutex is AsyncSemaphore(1)).
// State: an AtomicInteger of permits (>= 0) or waiters (< 0) or "failed" (Int.MinValue), plus a
// ConcurrentLinkedQueue of waiter promises. `acquire` CASes the counter down and only then enqueues its waiter;
// `release` CASes it up and, if there was a waiter, spins in `pollWaiter` until the waiter is in the queue
// (AsyncSemaphore.scala:69-79, 110-124, 141-161).
//
// Contract (AsyncSemaphore.scala:9-25, 95-99, 126-140): "An AsyncSemaphore is a traditional semaphore but with
// asynchronous execution. Grabbing a permit returns a `Future[Permit]`." `fail`: "Subsequent attempts to acquire a
// permit fail with `exc`. This semaphore's queued waiters are also failed with `exc`."
// Permits are not owned: `release` goes through the single shared Permit instance ("This method always return the
// same instance of [[Permit]]"), so any thread may release.
//
// The constructor takes the only permit, so the parallel part starts with none available.
// `state()` reads the test's own record of returned futures; it is only used after the parallel part.
//
// Second version: the first one labelled a call "granted" by polling its future after `acquire` had returned, so a
// concurrent `release` could satisfy a queued waiter in between (WRONG-TEST, out/logs/AsyncSemaphoreTest.run1-*).
// Now the label comes from the kind of future, which the CAS of `acquire` decides: a queued Waiter is a Promise
// (line 152), an immediate permit or failure is a constant future (lines 145, 150).
import com.twitter.concurrent.AsyncSemaphore
import com.twitter.concurrent.Permit
import com.twitter.util.Future
import com.twitter.util.Promise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AsyncSemaphoreTest {
    private val sem = AsyncSemaphore(1)
    private val permit: Permit = sem.acquire().poll().get().get()
    private val waiting = ArrayList<Future<Permit>>() // guarded by `this`

    @Operation fun acquire(): String {
        val f = sem.acquire()
        if (f !is Promise<*>) return if (f.poll().get().isReturn()) "granted" else "failed"
        synchronized(this) { waiting.add(f) }
        return "queued"
    }

    @Operation fun release() = permit.release()

    @Operation fun fail() = sem.fail(Intr("failed"))

    /** What became of the futures `acquire` returned pending, and the counters. */
    @Operation fun state(): String {
        val fs = synchronized(this) { ArrayList(waiting) }
        var granted = 0
        var failed = 0
        var pending = 0
        for (f in fs) {
            val r = f.poll()
            when {
                r.isEmpty() -> pending++
                r.get().isReturn() -> granted++
                else -> failed++
            }
        }
        return "granted=$granted failed=$failed pending=$pending " +
            "permits=${sem.numPermitsAvailable()} waiters=${sem.numWaiters()}"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // Releases hand the permit to waiters that may not be in the queue yet.
            addCustomScenario {
                parallel {
                    thread { actor(AsyncSemaphoreTest::acquire); actor(AsyncSemaphoreTest::acquire) }
                    thread { actor(AsyncSemaphoreTest::release); actor(AsyncSemaphoreTest::release) }
                }
                post { actor(AsyncSemaphoreTest::state) }
            }
            // Two waiters, two releases from the waiting threads themselves.
            addCustomScenario {
                parallel {
                    thread { actor(AsyncSemaphoreTest::acquire); actor(AsyncSemaphoreTest::release) }
                    thread { actor(AsyncSemaphoreTest::acquire); actor(AsyncSemaphoreTest::release) }
                }
                post { actor(AsyncSemaphoreTest::state) }
            }
            // Failing the semaphore while waiters are being added: every waiter fails, later acquires fail.
            addCustomScenario {
                parallel {
                    thread { actor(AsyncSemaphoreTest::acquire); actor(AsyncSemaphoreTest::acquire) }
                    thread { actor(AsyncSemaphoreTest::fail) }
                }
                post { actor(AsyncSemaphoreTest::state); actor(AsyncSemaphoreTest::acquire) }
            }
            // Fail against a release that hands the permit to a waiter.
            addCustomScenario {
                initial { actor(AsyncSemaphoreTest::acquire) }
                parallel {
                    thread { actor(AsyncSemaphoreTest::release) }
                    thread { actor(AsyncSemaphoreTest::fail) }
                }
                post { actor(AsyncSemaphoreTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}

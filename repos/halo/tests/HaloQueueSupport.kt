// Halo 2.28.0-beta.3 — helpers of the DefaultQueue tests. The tests live in run.halo.app.extension.controller because
// the DelayedEntry constructor that takes a delay (the one DefaultController.Worker and DefaultQueue use) is
// package-private.
package run.halo.app.extension.controller

import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Supplier

/** A clock the test advances; DefaultQueue and DelayedEntry read it through their `nowSupplier`. */
class ManualClock : Supplier<Instant> {
    private val millis = AtomicLong(1_000)
    override fun get(): Instant = Instant.ofEpochMilli(millis.get())
    fun advance(ms: Long) {
        millis.addAndGet(ms)
    }
}

/** What `DefaultController.Worker` puts back after a reconciliation that asks for a retry (DefaultController.java:225). */
fun entry(request: String, delayMs: Long, clock: ManualClock): RequestQueue.DelayedEntry<String> =
    RequestQueue.DelayedEntry(request, Duration.ofMillis(delayMs), clock)

/** Loads and links the classes the operations use once, outside the model checker. */
fun warmUpQueue() {
    val clock = ManualClock()
    val q = DefaultQueue<String>(clock, Duration.ZERO)
    check(q.add(entry("r2", 10, clock)))
    check(q.add(entry("r2", 0, clock)))
    check(q.addImmediately("r3"))
    clock.advance(10)
    val head = q.peek()
    check(head != null && head.getDelay(java.util.concurrent.TimeUnit.MILLISECONDS) <= 0)
    val first = q.take().entry
    q.done(first)
    val second = q.take().entry
    q.done(second)
    q.dispose()
}

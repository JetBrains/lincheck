// Verifier's re-run of F3 without concurrency and without Lincheck: one thread, the real JVM.
// failsafe 3.3.2 — Bulkhead: a tryAcquirePermit(Duration) that gives up leaves its waiter queued, and the next
// releasePermit hands the permit to that abandoned waiter.
import dev.failsafe.Bulkhead
import dev.failsafe.BulkheadFullException
import dev.failsafe.Failsafe
import dev.failsafe.function.CheckedRunnable
import org.junit.Test
import java.time.Duration

class VerifyBulkheadSingleThreadTest {
    // The calls of FindingBulkheadAbandonedWaiterTest, in one thread.
    @Test fun sequential() {
        val bulkhead = Bulkhead.of<Any?>(1)
        val first = bulkhead.tryAcquirePermit()
        val waited = bulkhead.tryAcquirePermit(Duration.ZERO)
        bulkhead.releasePermit()
        val after = (1..3).map { bulkhead.tryAcquirePermit() }
        println("HUNT_NOTE sequential: tryAcquirePermit()=$first tryAcquirePermit(ZERO)=$waited releasePermit() then tryAcquirePermit() x3 = $after")
        check(first && !waited) { "unexpected setup: first=$first waited=$waited" }
        check(after.first()) { "permit lost: nobody holds a permit, yet tryAcquirePermit() returns $after" }
    }

    // The same through the executor: a rejected execution (BulkheadExecutor.preExecute, zero maxWaitTime) leaves
    // its waiter queued; after the holder releases its permit, the next execution is rejected too.
    @Test fun executor() {
        val bulkhead = Bulkhead.builder<Any?>(1).withMaxWaitTime(Duration.ZERO).build()
        val executor = Failsafe.with(bulkhead)
        val held = bulkhead.tryAcquirePermit()
        val whileHeld = runs(executor)
        bulkhead.releasePermit()
        val afterRelease = (1..3).map { runs(executor) }
        println("HUNT_NOTE executor: held=$held run while held=$whileHeld, after releasePermit() run x3 = $afterRelease")
        check(held && whileHeld == "BulkheadFullException") { "unexpected setup: held=$held whileHeld=$whileHeld" }
        check(afterRelease.first() == "ran") { "permit lost: nobody holds a permit, yet the executions give $afterRelease" }
    }

    private fun runs(executor: dev.failsafe.FailsafeExecutor<Any?>): String = try {
        executor.run(CheckedRunnable { })
        "ran"
    } catch (e: BulkheadFullException) {
        "BulkheadFullException"
    }
}

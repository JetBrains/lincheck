// Apache Cassandra 5.0.9 — org.apache.cassandra.utils.concurrent.Condition.Async and CountDownLatch.Async
// (Awaitable.AsyncAwaitable): a waiter registers in a lazily created WaitQueue and re-checks the flag, the
// signaller sets the flag, signals the queue and clears the queue field with lazySet. No wakeup may be lost.
import org.apache.cassandra.utils.concurrent.Condition
import org.apache.cassandra.utils.concurrent.CountDownLatch
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/**
 * The block terminates only if await() returns, so a lost wakeup shows up as a deadlock reported by the checker.
 * The returned value is what the waiter saw after await() returned ("Returns true once signalled").
 */
class AwaitableLitmusTest {
    private fun condition(model: Model): Exploration<Boolean> = explore(model, invocations = 100_000) {
        val condition = Condition.newOneTimeCondition()
        var seen = false
        val waiter = thread { condition.awaitUninterruptibly(); seen = condition.isSignalled }
        val waiter2 = thread { condition.awaitUninterruptibly() }
        condition.signal()
        waiter.join(); waiter2.join()
        seen
    }

    private fun latch(model: Model): Exploration<Int> = explore(model, invocations = 100_000) {
        val latch = CountDownLatch.newCountDownLatch(2)
        var seen = -1
        val waiter = thread { latch.awaitUninterruptibly(); seen = latch.count() }
        val counter = thread { latch.decrement() }
        latch.decrement()
        waiter.join(); counter.join()
        seen
    }

    private fun <T> verify(e: Exploration<T>, expected: T) {
        println(e); println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "deadlock, failure or exception" }
        check(e.distinctValues == setOf(expected)) { "outcomes: ${e.distinctValues}" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() { verify(condition(Model.SC), true); verify(latch(Model.SC), 0) }
    @Test fun jmm() { verify(condition(Model.JMM), true); verify(latch(Model.JMM), 0) }
}

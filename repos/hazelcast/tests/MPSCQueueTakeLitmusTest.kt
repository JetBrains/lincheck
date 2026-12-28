// Hazelcast 5.7.0 — com.hazelcast.internal.util.concurrent.MPSCQueue with idleStrategy == null, the configuration of
// the partition operation threads (OperationExecutorImpl: "the normalQueue will be a blocking queue"):
// take() CASes the put-stack from null to BLOCKED and parks; offer() CASes BLOCKED away and unparks the consumer.
//
// Each block terminates only if every take() returns, so a lost wakeup shows up as a hang reported by the checker.
// The consumer thread is registered with setConsumerThread() before it starts, as the Javadoc asks
// ("should be called before the queue is safely published").
//
// First version: the three-thread program (two producers) timed out under both sc and jmm (120 s) after the
// one-producer program had been explored exhaustively. This version bounds the larger programs by an invocation
// budget, prints every exploration as soon as it ends, and does not require exhaustion.
import com.hazelcast.internal.util.concurrent.IdleStrategy
import com.hazelcast.internal.util.concurrent.MPSCQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class MPSCQueueTakeLitmusTest {
    /** One blocking take() against one offer(): the consumer may block before or after the offer. */
    private fun oneProducer(model: Model): Exploration<Int> = explore(model) {
        val q = MPSCQueue<Int>(null as IdleStrategy?)
        var got = -1
        val consumer = thread(start = false) { got = q.take() }
        q.setConsumerThread(consumer)
        consumer.start()
        val producer = thread { q.offer(1) }
        consumer.join(); producer.join()
        got
    }

    /** Two blocking take() calls against one producer offering twice: the second take() may block again. */
    private fun twoTakes(model: Model): Exploration<Int> = explore(model, invocations = 2_000) {
        val q = MPSCQueue<Int>(null as IdleStrategy?)
        var got = -1
        val consumer = thread(start = false) { val a = q.take(); val b = q.take(); got = a * 10 + b }
        q.setConsumerThread(consumer)
        consumer.start()
        val producer = thread { q.offer(1); q.offer(2) }
        consumer.join(); producer.join()
        got
    }

    /** One blocking take() against two producers; after the threads end, the main thread polls the other element. */
    private fun twoProducers(model: Model): Exploration<Int> = explore(model, invocations = 1_000) {
        val q = MPSCQueue<Int>(null as IdleStrategy?)
        var got = -1
        val consumer = thread(start = false) { got = q.take() }
        q.setConsumerThread(consumer)
        consumer.start()
        val p1 = thread { q.offer(1) }
        val p2 = thread { q.offer(2) }
        consumer.join(); p1.join(); p2.join()
        got * 10 + (q.poll() ?: 0)
    }

    private fun <T> verify(name: String, explore: () -> Exploration<T>, expected: Set<T>) {
        val start = System.nanoTime()
        val e = explore()
        println("== $name: ${(System.nanoTime() - start) / 1_000_000} ms")
        println(e); println(e.stats)
        System.out.flush()
        check(e.failure == null && e.exceptions.isEmpty()) { "$name: hang, failure or exception" }
        check(expected.containsAll(e.distinctValues)) { "$name: outcomes ${e.distinctValues}" }
    }

    private fun all(model: Model) {
        verify("oneProducer", { oneProducer(model) }, setOf(1))
        verify("twoTakes", { twoTakes(model) }, setOf(12))
        verify("twoProducers", { twoProducers(model) }, setOf(12, 21))
    }

    @Test fun sc() = all(Model.SC)
    @Test fun jmm() = all(Model.JMM)
}

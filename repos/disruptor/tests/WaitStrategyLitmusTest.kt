// LMAX Disruptor 4.0.0 — the blocking wait strategies: is a wake-up ever lost?
// A consumer blocks in SequenceBarrier.waitFor(0) while another thread publishes event 0 or alerts the barrier.
// LiteBlockingWaitStrategy elides the notification unless a waiter has raised signalNeeded
// ("should be considered experimental as I have not full proved the correctness of the lock elision code"):
// the waiter sets the flag and then re-reads the cursor, the publisher writes the cursor and then swaps the flag.
// A lost wake-up shows up as a deadlock of the consumer thread.
import com.lmax.disruptor.AlertException
import com.lmax.disruptor.BlockingWaitStrategy
import com.lmax.disruptor.LiteBlockingWaitStrategy
import com.lmax.disruptor.RingBuffer
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class WaitStrategyLitmusTest {
    /** The consumer waits for event 0, the producer publishes it; returns what waitFor(0) returned. */
    private fun publish(model: Model, lite: Boolean): Exploration<Long> = explore(model) {
        val ring = RingBuffer.createSingleProducer(
            Events.FACTORY, 2, if (lite) LiteBlockingWaitStrategy() else BlockingWaitStrategy()
        )
        val barrier = ring.newBarrier()
        var available = -9L
        val consumer = thread { available = barrier.waitFor(0) }
        val producer = thread { ring.publishEvent(Events.SET, 1) }
        producer.join(); consumer.join()
        available
    }

    /** The consumer waits for an event that never comes, another thread alerts the barrier; waitFor must throw. */
    private fun alert(model: Model, lite: Boolean): Exploration<String> = explore(model) {
        val ring = RingBuffer.createSingleProducer(
            Events.FACTORY, 2, if (lite) LiteBlockingWaitStrategy() else BlockingWaitStrategy()
        )
        val barrier = ring.newBarrier()
        var result = "none"
        val consumer = thread {
            result = try {
                "returned ${barrier.waitFor(0)}"
            } catch (e: AlertException) {
                "alerted"
            }
        }
        val alerter = thread { barrier.alert() }
        alerter.join(); consumer.join()
        result
    }

    private fun <T> verify(name: String, e: Exploration<T>, expected: Set<T>) {
        println("== $name")
        println(e)
        println(e.stats)
        check(e.failure == null) { "$name: the model checker reported a failure (deadlock = lost wake-up)" }
        check(e.exceptions.isEmpty()) { "$name: exceptions" }
        check(e.exhausted) { "$name: not exhausted" }
        check(e.distinctValues == expected) { "$name: outcomes ${e.distinctValues}, expected $expected" }
    }

    private fun check(model: Model) {
        verify("LiteBlockingWaitStrategy publish under $model", publish(model, lite = true), setOf(0L))
        verify("LiteBlockingWaitStrategy alert under $model", alert(model, lite = true), setOf("alerted"))
        verify("BlockingWaitStrategy publish under $model", publish(model, lite = false), setOf(0L))
        verify("BlockingWaitStrategy alert under $model", alert(model, lite = false), setOf("alerted"))
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}

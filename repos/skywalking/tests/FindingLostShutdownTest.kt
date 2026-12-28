// SkyWalking OAP 10.1.0 — consumer.ConsumeDriver / consumer.ConsumerThread life cycle:
// begin() immediately followed by close(), the calls behind DataCarrier.consume() and DataCarrier.shutdownConsumers().
// ConsumerThread.run() starts with `running = true`, so a shutdown() that arrives before the new thread
// has executed that line is overwritten and the consumer thread polls for ever.
import org.apache.skywalking.oap.server.library.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.oap.server.library.datacarrier.buffer.Channels
import org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumeDriver
import org.apache.skywalking.oap.server.library.datacarrier.consumer.IConsumer
import org.apache.skywalking.oap.server.library.datacarrier.partition.SimpleRollingPartitioner
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

/**
 * The consumer of the probe. It never spins on its own: every poll of the empty channel waits until close()
 * has returned. A consumer thread that honours the shutdown polls at most twice after that
 * (the loop iteration in progress and the final drain); the third poll proves that the loop condition
 * was evaluated after close() had returned and was still true. The probe then closes the driver once more,
 * so that the thread terminates and every execution is finite.
 */
class ShutdownProbe(
    private val channels: Channels<Int>,
    private val closeReturned: CountDownLatch,
    private val exited: CountDownLatch,
) : IConsumer<Int> {
    @JvmField var driver: ConsumeDriver<Int>? = null
    @JvmField var pollsAfterClose = 0
    @JvmField var lost = false

    override fun consume(data: MutableList<Int>?) {}
    override fun onError(data: MutableList<Int>?, t: Throwable?) {}

    override fun nothingToConsume() {
        closeReturned.await()
        if (++pollsAfterClose == 3) {
            lost = true
            driver!!.close(channels)
        }
    }

    override fun onExit() = exited.countDown()
}

/** begin(); close(); returns true if the consumer thread was still polling after close() had returned. */
fun beginThenClose(): Boolean {
    val channels = Channels<Int>(1, 1, SimpleRollingPartitioner<Int>(), BufferStrategy.IF_POSSIBLE)
    val closeReturned = CountDownLatch(1)
    val exited = CountDownLatch(1)
    val probe = ShutdownProbe(channels, closeReturned, exited)
    val driver = ConsumeDriver<Int>("probe", channels, probe, 1, 0L)
    probe.driver = driver
    driver.begin(channels)
    driver.close(channels)
    closeReturned.countDown()
    exited.await()
    return probe.lost
}

class FindingLostShutdownTest {
    /** Real threads, no model checker: how often is the shutdown lost on this machine? */
    @Test fun stress() {
        val runs = 200
        val lost = (1..runs).count { beginThenClose() }
        println("shutdown lost in $lost of $runs runs")
        assertEquals("runs in which the consumer thread kept polling after close() had returned", 0, lost)
    }

    private fun check(model: Model) {
        val e = explore(model, stopOnException = true) {
            check(!beginThenClose()) { "the consumer thread kept polling after close() had returned" }
        }
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue("exceptions: ${e.exceptions}", e.exceptions.isEmpty())
    }

    /** The classic model checker: interleavings of the real threads on real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(20_000) {
        check(!beginThenClose()) { "the consumer thread kept polling after close() had returned" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}

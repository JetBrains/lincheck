// SkyWalking Java agent 9.6.0 (apm-agent-core; DataCarrier bundled as java-agent-datacarrier 9.6.0) —
// consumer.ConsumeDriver / consumer.ConsumerThread life cycle: begin() immediately followed by close(),
// the calls behind DataCarrier.consume(consumer, 1) and DataCarrier.shutdownConsumers().
// The first run found the lost shutdown in the OAP's copy (F40); this test checks the agent's copy, which
// received the ConsumeDriver fix of apache/skywalking-java #748 but still starts ConsumerThread.run() with `running = true`.
//
// The package is the library's: the probe stops its own thread through the package-private ConsumerThread.shutdown(),
// because a second ConsumeDriver.close() returns at once (`if (!running) return;`, ConsumeDriver.java:130).
package org.apache.skywalking.apm.commons.datacarrier.consumer

import org.apache.skywalking.apm.commons.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.apm.commons.datacarrier.buffer.Channels
import org.apache.skywalking.apm.commons.datacarrier.partition.SimpleRollingPartitioner
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Properties
import java.util.concurrent.CountDownLatch

/**
 * The consumer of the probe. Every poll of the empty channel waits until close() has returned.
 * A consumer thread that honours the shutdown polls at most twice after that (the loop iteration in progress
 * and the final drain); the third poll proves that the loop condition was read as true after close() had returned.
 * The probe then stops its own thread, so that every run ends.
 */
class ShutdownProbe(
    private val closeReturned: CountDownLatch,
    private val exited: CountDownLatch,
) : IConsumer<Int> {
    @JvmField var pollsAfterClose = 0
    @JvmField var lost = false

    override fun init(properties: Properties?) {}
    override fun consume(data: MutableList<Int>?) {}
    override fun onError(data: MutableList<Int>?, t: Throwable?) {}

    override fun nothingToConsume() {
        closeReturned.await()
        if (++pollsAfterClose == 3) {
            lost = true
            (Thread.currentThread() as ConsumerThread<*>).shutdown()
        }
    }

    override fun onExit() = exited.countDown()
}

/** begin(); close(); returns true if the consumer thread was still polling after close() had returned. */
fun beginThenClose(): Boolean {
    val channels = Channels<Int>(1, 1, SimpleRollingPartitioner<Int>(), BufferStrategy.IF_POSSIBLE)
    val closeReturned = CountDownLatch(1)
    val exited = CountDownLatch(1)
    val probe = ShutdownProbe(closeReturned, exited)
    val driver = ConsumeDriver<Int>("probe", channels, probe, 1, 0L)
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

// Flink 2.3.1 (flink-runtime) — LocalBufferPool.requestMemorySegmentBlocking() against the recycle that makes a
// segment available: a lost wakeup shows up as a hang reported by the checker.
//
// requestMemorySegmentBlocking (LocalBufferPool.java:377-390) loops: requestMemorySegment() under the pool's
// monitor, and when it gets nothing it waits on getAvailableFuture().get(), a read of the AvailabilityHelper's
// plain future field outside the monitor. recycle() (lines 579-609) adds the segment under the monitor, swaps the
// future for AVAILABLE and completes the old one after leaving the monitor.
// The second program goes through the global pool: the local pool registers
// `networkBufferPool.getAvailableFuture().thenRun(this::onGlobalPoolAvailable)` (lines 482-491) and another pool's
// return into the NetworkBufferPool completes it (NetworkBufferPool.java:303-316) from the returning thread.
package org.apache.flink.runtime.io.network.buffer

import org.apache.flink.core.memory.MemorySegment
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** One segment in all; the main thread holds it. One thread blocks for a segment, the other recycles the held one. */
fun blockingRequestVsRecycle(): Int {
    val global = globalPoolWith(1)
    val pool = LocalBufferPool(global, 1, 1)
    val held = pool.requestMemorySegment()!!
    var got: MemorySegment? = null
    val requester = thread { got = pool.requestMemorySegmentBlocking() }
    val recycler = thread { pool.recycle(held) }
    requester.join()
    recycler.join()
    return if (got === held) 1 else 0
}

/**
 * Two global segments; another pool holds one. The local pool (size 2) hands out its segment and has to wait for
 * the global pool; one thread requests twice (the second time blocking), the other pool returns its segment.
 */
fun blockingRequestVsGlobalReturn(): Int {
    val global = globalPoolWith(2)
    val pool = LocalBufferPool(global, 1, 2)
    pool.setNumBuffers(2)
    val otherPools = global.requestPooledMemorySegment()!!
    var first: MemorySegment? = null
    var second: MemorySegment? = null
    val requester = thread {
        first = pool.requestMemorySegment()
        second = pool.requestMemorySegmentBlocking()
    }
    val returner = thread { global.recyclePooledMemorySegment(otherPools) }
    requester.join()
    returner.join()
    return if (first != null && second === otherPools) 1 else 0
}

class LocalBufferPoolBlockingLitmusTest {
    private fun verify(name: String, model: Model, program: () -> Int) {
        val e = explore(model, invocations = 5_000) { program() }
        println("== $name under $model")
        println(e)
        println(e.stats)
        System.out.flush()
        check(e.failure == null && e.exceptions.isEmpty()) { "$name: hang, failure or exception, see above" }
        check(e.distinctValues == setOf(1)) { "$name: outcomes ${e.distinctValues}; expected only 1" }
    }

    private fun all(model: Model) {
        verify("blockingRequestVsRecycle", model) { blockingRequestVsRecycle() }
        verify("blockingRequestVsGlobalReturn", model) { blockingRequestVsGlobalReturn() }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) { check(blockingRequestVsRecycle() == 1) }
        Lincheck.runConcurrentTest(2_000) { check(blockingRequestVsGlobalReturn() == 1) }
    }
    @Test fun sc() = all(Model.SC)
    @Test fun jmm() = all(Model.JMM)
}

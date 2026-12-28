// Flink 2.3.1 (flink-runtime) — LocalBufferPool over the real NetworkBufferPool, checked for linearizability under
// sequential consistency and under the relaxed Java memory model.
//
// LocalBufferPool guards its state with the monitor of `availableMemorySegments` and keeps its availability in an
// AvailabilityHelper (a plain CompletableFuture field, AvailabilityProvider.java:97) that getAvailableFuture()
// reads without the monitor (LocalBufferPool.java:698-701). When it cannot fetch a segment from the global pool it
// registers `networkBufferPool.getAvailableFuture().thenRun(this::onGlobalPoolAvailable)` (lines 482-491), and the
// global pool completes that future from whichever thread recycles a segment into it.
//
// The global pool is a real NetworkBufferPool built with zero off-heap segments and seeded with two heap segments
// through its own recyclePooledMemorySegment() (off-heap memory is not modelled by the checkers). The local pool is
// built with its package-private constructor (1 required segment, at most 2), as NetworkBufferPool.createBufferPool
// does after its accounting checks. Operations:
//   request(t)     LocalBufferPool.requestMemorySegment(); a returned segment is kept by the calling thread t
//   recycle(t)     LocalBufferPool.recycle(segment) of a segment thread t keeps, if any
//   available()    LocalBufferPool.isAvailable()
//   resize(n)      LocalBufferPool.setNumBuffers(n), n in 1..2 (what NetworkBufferPool.redistributeBuffers calls
//                  from other threads when pools are created or destroyed)
//   otherTakes()   another pool takes a segment from the global pool (NetworkBufferPool.requestPooledMemorySegment)
//   otherReturns() that pool returns it (NetworkBufferPool.recyclePooledMemorySegment)
// The segments a scenario thread gets from the local pool stay in that thread's own deque (ThreadIdGen: 0 is the
// init part, 1..2 the parallel threads, 3 the post part), so request/recycle and the deque update never race.
// The other pool's segments sit in one deque, and otherTakes/otherReturns hold a test monitor around the global call
// and the deque update, so each is atomic for the sequential specification (the class itself run sequentially).
// (The first version kept both in shared deques and called the global pool outside any test lock: otherReturns could
// find the deque empty while otherTakes had already taken the segment, a non-atomic test operation reported as a
// linearizability failure; logs in out/logs/wrong-test/.)
// LocalBufferPool's own consistency check (checkConsistentAvailability, lines 565-572, an IllegalStateException)
// runs inside most operations, so an inconsistent availability state also shows up as an exception.
package org.apache.flink.runtime.io.network.buffer

import org.apache.flink.core.memory.MemorySegment
import org.apache.flink.core.memory.MemorySegmentFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.ArrayDeque

/** A real NetworkBufferPool that holds [n] heap segments of 32 bytes and no off-heap memory. */
fun globalPoolWith(n: Int): NetworkBufferPool {
    val global = NetworkBufferPool(0, 32)
    var i = 0
    while (i < n) {
        global.recyclePooledMemorySegment(MemorySegmentFactory.wrap(ByteArray(32)))
        i++
    }
    return global
}

@Param(name = "n", gen = IntGen::class, conf = "1:2")
@Param(name = "t", gen = ThreadIdGen::class)
class LocalBufferPoolTest {
    private val global = globalPoolWith(2)
    private val pool = LocalBufferPool(global, 1, 2)
    private val ours = Array(4) { ArrayDeque<MemorySegment>() }   // slot = thread id, used by that thread only
    private val others = ArrayDeque<MemorySegment>()                // guarded by `othersLock`
    private val othersLock = Any()

    @Operation fun request(@Param(name = "t") t: Int): Boolean {
        val s = pool.requestMemorySegment() ?: return false
        ours[t].addLast(s)
        return true
    }

    @Operation fun recycle(@Param(name = "t") t: Int): Boolean {
        val s = ours[t].pollFirst() ?: return false
        pool.recycle(s)
        return true
    }

    @Operation fun available(): Boolean = pool.isAvailable()

    @Operation fun resize(@Param(name = "n") n: Int) = pool.setNumBuffers(n)

    @Operation fun otherTakes(): Boolean = synchronized(othersLock) {
        val s = global.requestPooledMemorySegment()
        if (s != null) others.addLast(s)
        s != null
    }

    @Operation fun otherReturns(): Boolean = synchronized(othersLock) {
        val s = others.pollFirst()
        if (s != null) global.recyclePooledMemorySegment(s)
        s != null
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The other pool takes the second global segment, then the local pool hands out its only segment:
            // its request registers on the global pool's future (pool size 2, 1 requested, global pool empty),
            // which the other pool's return completes from the returning thread.
            addCustomScenario {
                initial {
                    actor(LocalBufferPoolTest::resize, 2)
                    actor(LocalBufferPoolTest::otherTakes)
                    actor(LocalBufferPoolTest::request, 0)
                }
                parallel {
                    thread { actor(LocalBufferPoolTest::request, 1); actor(LocalBufferPoolTest::available) }
                    thread { actor(LocalBufferPoolTest::otherReturns); actor(LocalBufferPoolTest::available) }
                }
                post { actor(LocalBufferPoolTest::request, 3) }
            }
            // A shrink racing with a request and a recycle: the recycled segment may be excess and go back to the
            // global pool.
            addCustomScenario {
                initial {
                    actor(LocalBufferPoolTest::resize, 2)
                    actor(LocalBufferPoolTest::request, 0)
                }
                parallel {
                    thread { actor(LocalBufferPoolTest::resize, 1); actor(LocalBufferPoolTest::available) }
                    thread { actor(LocalBufferPoolTest::request, 2); actor(LocalBufferPoolTest::recycle, 2) }
                }
                post { actor(LocalBufferPoolTest::available) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

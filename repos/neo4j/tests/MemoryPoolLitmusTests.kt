// Neo4j 2026.10.2 (neo4j-common) — org.neo4j.memory.MemoryPoolImpl
// ("A pool of memory that can be limited. The implementation is thread-safe.";
//  constructor: "@param strict if true enforce limit by throwing exception").
//
// reserveHeap / reserveNative run reserveMemory(bytes, poolCounter, complementPoolValue):
//     long max = strict ? maxMemory.getAcquire() : Long.MAX_VALUE;
//     long newCounterValue = poolCounter.addAndGet(bytes);                         // volatile read-modify-write
//     if (strict) {
//         long localTotal = newCounterValue + complementPoolValue.getAcquire();    // acquire read of the OTHER counter
//         if (localTotal > max) { poolCounter.addAndGet(-bytes); throw ... }
//     }
// One thread reserving heap and one reserving native memory each write their own counter and then read the
// other one: a store-buffering shape whose reads are not volatile.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.neo4j.memory.MemoryLimitExceededException
import org.neo4j.memory.MemoryPoolImpl
import kotlin.concurrent.thread

/**
 * The two accesses of reserveMemory through methods that cannot throw:
 * reserveHeapNoThrow is `usedHeapBytes.addAndGet(bytes)`, usedNative() is `usedNativeBytes.getAcquire()`
 * (and symmetrically). Outcome "usedNative=0 usedHeap=0" means that each thread missed the other's reservation.
 */
class MemoryPoolCounterSbLitmusTest {
    private fun run(model: Model, stop: Boolean): Exploration<String> =
        explore(model, stopOnException = stop) {
            val pool = MemoryPoolImpl(100L, true, "test.limit")
            var nativeSeenByHeapThread = -1L
            var heapSeenByNativeThread = -1L
            val t1 = thread { pool.reserveHeapNoThrow(6L); nativeSeenByHeapThread = pool.usedNative() }
            val t2 = thread { pool.reserveNativeNoThrow(6L); heapSeenByNativeThread = pool.usedHeap() }
            t1.join(); t2.join()
            if (stop && nativeSeenByHeapThread == 0L && heapSeenByNativeThread == 0L) {
                error("both threads missed the other thread's reservation")
            }
            "usedNative=$nativeSeenByHeapThread usedHeap=$heapSeenByNativeThread"
        }

    private fun verify(model: Model) {
        val all = run(model, false)
        printExploration("MemoryPoolImpl counters, $model", all)
        check(all.failure == null) { "checker failure" }
        check(all.exceptions.isEmpty()) { "exceptions: ${all.exceptions}" }
        if (!all.exhausted) println("NOTE: not exhausted within the invocation budget")
        val weak = all.values.count { it == "usedNative=0 usedHeap=0" }
        if (weak > 0) {
            println("VIOLATION under $model: $weak of ${all.values.size} executions end with usedNative=0 usedHeap=0")
            printExploration("MemoryPoolImpl counters, $model, first violating execution", run(model, true))
            throw AssertionError("both threads missed the other thread's reservation in $weak executions")
        }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

/**
 * The limit itself: a strict pool of 10 bytes, one thread reserves 6 bytes of heap, the other 6 bytes of native
 * memory. In every interleaving at least one of them gets a MemoryLimitExceededException;
 * "heap=true native=true" means that 12 bytes were granted from a 10-byte pool.
 */
class MemoryPoolLimitLitmusTest {
    private fun run(model: Model, stop: Boolean): Exploration<String> =
        explore(model, stopOnException = stop) {
            val pool = MemoryPoolImpl(10L, true, "test.limit")
            var heapGranted = false
            var nativeGranted = false
            val t1 = thread {
                heapGranted = try { pool.reserveHeap(6L); true } catch (e: MemoryLimitExceededException) { false }
            }
            val t2 = thread {
                nativeGranted = try { pool.reserveNative(6L); true } catch (e: MemoryLimitExceededException) { false }
            }
            t1.join(); t2.join()
            val used = pool.totalUsed()
            if (stop && heapGranted && nativeGranted) error("12 bytes granted from a pool of 10: used=$used")
            "heap=$heapGranted native=$nativeGranted used=$used"
        }

    /** Loads and initialises everything the exception path needs before the checker starts. */
    private fun warmUp() {
        val pool = MemoryPoolImpl(10L, true, "test.limit")
        pool.reserveHeap(6L)
        try {
            pool.reserveNative(6L)
            error("expected a MemoryLimitExceededException")
        } catch (e: MemoryLimitExceededException) {
            println("warm-up (no checker): ${e.message}; used=${pool.totalUsed()}")
        }
    }

    private fun verify(model: Model) {
        warmUp()
        val all = run(model, false)
        printExploration("MemoryPoolImpl limit, $model", all)
        check(all.failure == null) { "checker failure" }
        check(all.exceptions.isEmpty()) { "exceptions: ${all.exceptions}" }
        if (!all.exhausted) println("NOTE: not exhausted within the invocation budget")
        val over = all.values.count { it.startsWith("heap=true native=true") }
        if (over > 0) {
            println("VIOLATION under $model: $over of ${all.values.size} executions grant both reservations")
            printExploration("MemoryPoolImpl limit, $model, first violating execution", run(model, true))
            throw AssertionError("limit exceeded without an exception in $over executions")
        }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

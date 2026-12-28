// MongoDB Java driver 5.17.0 — com.mongodb.internal.connection.ConcurrentPool (package-private API used by
// DefaultConnectionPool): permits (StateAndPermits: ReentrantLock + volatile `permits`, `paused`, `closed`)
// plus the idle items in a java.util.concurrent.ConcurrentLinkedDeque.
//
// Class annotated @ThreadSafe (ConcurrentPool.java:312, StateAndPermits); the annotation's Javadoc:
// "no sequences of accesses (reads and writes to public fields, calls to public methods) may put the object into an
// invalid state, regardless of the interleaving of those actions by the runtime".
//
// An item has one owner between get and release: every scenario thread (and the init and post part) keeps its item
// in its own slot (ThreadIdGen). maxSize = 4 is at least the number of slots, so a get never finds the permits
// exhausted: get(0, ms) would otherwise call Condition.awaitNanos(0) in a loop, and the checker's clock does not
// advance (see RESULT.md). close() is left out here: its races are the subject of the two Finding tests.
// getInUseCount/getAvailableCount/getCount are statistics and are left out.
package com.mongodb.internal.connection

import com.mongodb.MongoException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

@Param(name = "thread", gen = ThreadIdGen::class)
class ConcurrentPoolTest {
    private val items = PoolItems()
    private val pool = ConcurrentPool(4, items)
    private val held = arrayOfNulls<PoolItem>(4)   // slot = thread id (0 = init part, 3 = post part)

    private fun keep(thread: Int, item: PoolItem): String {
        held[thread] = item
        return when {
            item.closes.get() > 0 -> "closed item"
            item.handOuts.getAndIncrement() == 0 -> "new"
            else -> "reused"
        }
    }

    /** get(0 ms): an idle item if there is one, otherwise a new one. */
    @Operation fun get(@Param(name = "thread") thread: Int): String {
        if (held[thread] != null) return "busy"
        return keep(thread, pool.get(0, TimeUnit.MILLISECONDS))
    }

    /** getImmediate: an idle item or null; "never creates a new element". */
    @Operation fun getImmediate(@Param(name = "thread") thread: Int): String {
        if (held[thread] != null) return "busy"
        val item = pool.getImmediate() ?: return "none"
        return keep(thread, item)
    }

    @Operation fun release(@Param(name = "thread") thread: Int): Boolean {
        val item = held[thread] ?: return false
        held[thread] = null
        pool.release(item)
        return true
    }

    /** release(t, prune = true): "true if the item should be closed". */
    @Operation fun discard(@Param(name = "thread") thread: Int): Boolean {
        val item = held[thread] ?: return false
        held[thread] = null
        pool.release(item, true)
        return true
    }

    /** Closes every idle item (PoolItems.shouldPrune is always true). */
    @Operation fun prune() = pool.prune()

    @Operation fun pause() = pool.pause { MongoException("paused") }

    @Operation fun ready() = pool.ready()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

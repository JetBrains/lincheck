// MongoDB Java driver 5.17.0 — ConcurrentPool: an item released while the pool is being closed stays in the closed
// pool, open, forever. release() checks `closed` (ConcurrentPool.java:118) and only later adds the item to the idle
// deque (:126); close() sets `closed` (:421) and then closes and removes the idle items (:244-249).
// If close() runs between the check and the add, it finds the deque empty and the item is added after it.
//
// Contract: CMAP spec (mongodb/specifications@135c9d8292d1, connection-monitoring-and-pooling.md:249-251, :389-392):
// "When a Pool is closed ... Checking in a Connection to the Pool automatically closes the Connection";
// "When a pool is closed, it MUST first close all available Connections in that pool";
// "In use Connections MUST be closed when they are checked in to the closed pool."
// ConcurrentPool.close Javadoc (:238): "Clears the pool of all objects."
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class FindingPoolReleaseCloseTest {
    private val items = PoolItems()
    private val pool = ConcurrentPool(2, items)
    private val held = arrayOfNulls<PoolItem>(2)

    @Operation fun get(h: Int): Boolean {
        held[h] = pool.get(0, TimeUnit.MILLISECONDS)
        return true
    }

    @Operation fun release(h: Int) {
        val item = held[h]!!
        held[h] = null
        pool.release(item)
    }

    @Operation fun close() = pool.close()

    /** Idle items left in the pool; read after all threads finished. */
    @Operation fun idle(): Int = pool.getAvailableCount()

    /** Items that were created and never closed; read after all threads finished. */
    @Operation fun open(): Int = items.openCount()

    // One item in use; its owner returns it while another thread closes the pool.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingPoolReleaseCloseTest::get, 0) }
                parallel {
                    thread { actor(FindingPoolReleaseCloseTest::release, 0) }
                    thread { actor(FindingPoolReleaseCloseTest::close) }
                }
                post {
                    actor(FindingPoolReleaseCloseTest::idle)
                    actor(FindingPoolReleaseCloseTest::open)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

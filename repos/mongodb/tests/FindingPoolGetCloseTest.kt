// MongoDB Java driver 5.17.0 — ConcurrentPool: get() can hand out an item that a concurrent close() closes.
// get() takes a permit, checking `closed` under the lock (ConcurrentPool.java:153, :362-364), and only then polls the
// idle deque (:157); close() sets `closed` (:421), takes each idle item from the deque's iterator (:246), closes it
// (:247) and only then removes it (:248). A get that took its permit before close() can poll the item in between.
//
// Contract: CMAP spec (mongodb/specifications@135c9d8292d1, connection-monitoring-and-pooling.md:389-392):
// "When a pool is closed, it MUST first close all available Connections in that pool ...
// In use Connections MUST be closed when they are checked in to the closed pool." — a checked-out connection is not
// closed by close(); here the caller of get() receives a connection that close() treated as available and closed.
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class FindingPoolGetCloseTest {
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

    /** State of the item that holder h got: "none", "open" or "closed"; read after all threads finished. */
    @Operation fun heldItem(h: Int): String {
        val item = held[h] ?: return "none"
        return if (item.closes.get() == 0) "open" else "closed"
    }

    // One idle item; one thread gets an item while another closes the pool.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingPoolGetCloseTest::get, 0)
                    actor(FindingPoolGetCloseTest::release, 0)
                }
                parallel {
                    thread { actor(FindingPoolGetCloseTest::get, 1) }
                    thread { actor(FindingPoolGetCloseTest::close) }
                }
                post { actor(FindingPoolGetCloseTest::heldItem, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

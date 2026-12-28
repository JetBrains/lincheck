// MongoDB Java driver 5.17.0 — ConcurrentPool, small custom scenarios for the experimental checker, which runs out of
// time on the random scenarios of ConcurrentPoolTest (lock-heavy code, defect L26).
// maxSize = 1: one permit and one item. In the parallel part only getImmediate is used, which never waits
// (StateAndPermits.acquirePermitImmediate, ConcurrentPool.java:339-350).
// Contract: @ThreadSafe (ConcurrentPool.java:312); an item is handed to one owner at a time, and prune() closes only
// idle items it removed itself (`available.remove(cur)`, :188).
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConcurrentPoolHandOffTest {
    private val items = PoolItems()
    private val pool = ConcurrentPool(1, items)
    private val held = arrayOfNulls<PoolItem>(3)

    /** Used only while a permit is free. */
    @Operation fun get(h: Int): Boolean {
        held[h] = pool.get(0, TimeUnit.MILLISECONDS)
        return true
    }

    @Operation fun release(h: Int) {
        val item = held[h]!!
        held[h] = null
        pool.release(item)
    }

    @Operation fun getImmediate(h: Int): String {
        val item = pool.getImmediate() ?: return "none"
        held[h] = item
        return if (item.closes.get() > 0) "closed item" else "item"
    }

    @Operation fun prune() = pool.prune()

    /** Read after all threads finished. */
    @Operation fun idle(): Int = pool.getAvailableCount()

    /** Read after all threads finished. */
    @Operation fun open(): Int = items.openCount()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            // two takers, one permit, one idle item
            addCustomScenario {
                initial {
                    actor(ConcurrentPoolHandOffTest::get, 0)
                    actor(ConcurrentPoolHandOffTest::release, 0)
                }
                parallel {
                    thread { actor(ConcurrentPoolHandOffTest::getImmediate, 1) }
                    thread { actor(ConcurrentPoolHandOffTest::getImmediate, 2) }
                }
                post { actor(ConcurrentPoolHandOffTest::idle) }
            }
            // a taker against prune()
            addCustomScenario {
                initial {
                    actor(ConcurrentPoolHandOffTest::get, 0)
                    actor(ConcurrentPoolHandOffTest::release, 0)
                }
                parallel {
                    thread { actor(ConcurrentPoolHandOffTest::getImmediate, 1) }
                    thread { actor(ConcurrentPoolHandOffTest::prune) }
                }
                post {
                    actor(ConcurrentPoolHandOffTest::idle)
                    actor(ConcurrentPoolHandOffTest::open)
                }
            }
            // a taker against the owner returning the only item (item first, then the permit: :126, :129)
            addCustomScenario {
                initial { actor(ConcurrentPoolHandOffTest::get, 0) }
                parallel {
                    thread { actor(ConcurrentPoolHandOffTest::release, 0) }
                    thread { actor(ConcurrentPoolHandOffTest::getImmediate, 1) }
                }
                post {
                    actor(ConcurrentPoolHandOffTest::idle)
                    actor(ConcurrentPoolHandOffTest::getImmediate, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

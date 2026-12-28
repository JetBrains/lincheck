// httpcore5 5.5 — RouteSegmentedConnPool: a lease that starts while the only connection is being released
// can be left waiting although the released connection sits idle in the pool.
// release() looks for a waiter (RouteSegmentedConnPool.java:429) before it returns the entry to the idle list (430);
// lease() adds its waiter (311) and then looks at the idle list once more (315). When both look before the other has
// written, the waiter stays queued and nothing serves it: release() only registers the route (432-433) for the
// round-robin helper, which runs only from 8 pending routes up (86, 979).
package org.apache.hc.core5.pool

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRouteSegmentedLostWakeupTest {
    private val callback = HoldingCallback()
    private val pool = RouteSegmentedConnPool<String, Conn>(
        1, 1, null, PoolReusePolicy.LIFO, NoopDisposal(), null, ZeroClock())

    /** Whether the future returned by `lease` is already complete. */
    @Operation fun lease(): Boolean = pool.lease(ROUTE, null, null, callback).isDone

    /** Releases (as reusable) one entry the client holds; `false` if it holds none. */
    @Operation fun releaseOne(): Boolean {
        val entry = callback.held.poll() ?: return false
        pool.release(entry, true)
        return true
    }

    @Operation fun stats(): String = pool.getStats(ROUTE).let { "leased=${it.leased} available=${it.available} pending=${it.pending}" }

    // The only connection is leased; one thread releases it while another leases. In either order the second lease
    // ends up owning the connection: afterwards one entry is leased, none is idle, nobody waits,
    // and a further lease has to wait (false).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingRouteSegmentedLostWakeupTest::lease) }
                parallel {
                    thread { actor(FindingRouteSegmentedLostWakeupTest::releaseOne) }
                    thread { actor(FindingRouteSegmentedLostWakeupTest::lease) }
                }
                post {
                    actor(FindingRouteSegmentedLostWakeupTest::stats)
                    actor(FindingRouteSegmentedLostWakeupTest::lease)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = FindingRouteSegmentedLostWakeupTest()
            warmUp.lease(); warmUp.lease(); warmUp.releaseOne(); warmUp.releaseOne(); warmUp.lease(); warmUp.stats()
        }
    }
}

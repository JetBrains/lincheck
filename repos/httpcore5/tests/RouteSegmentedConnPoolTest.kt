// httpcore5 5.5 — org.apache.hc.core5.pool.RouteSegmentedConnPool (the lock-free OFFLOCK pool, @Experimental,
// SAFE_CONDITIONAL): lease and release of one route with one connection.
package org.apache.hc.core5.pool

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * One route, at most one connection (per route and in total), no time to live, a clock that never moves.
 *
 * Custom scenarios only: the entries the client holds arrive through the lease callback, which a pool runs after it
 * has reserved the connection, so a `releaseOne` racing with that callback could find nothing to release although
 * the lease "has happened" (a test artefact, seen with random scenarios on LaxConnPool). Here every parallel
 * `releaseOne` releases the entry leased before the parallel part.
 * Cross-route reclaim (two routes, total limit) is left out: it discards the victim on the disposer thread pool.
 */
class RouteSegmentedConnPoolTest {
    private val callback = HoldingCallback()
    private val pool = RouteSegmentedConnPool<String, Conn>(
        1, 1, null, PoolReusePolicy.LIFO, NoopDisposal(), null, ZeroClock())

    @Operation fun lease(): Boolean = pool.lease(ROUTE, null, null, callback).isDone

    @Operation fun releaseOne(): Boolean {
        val entry = callback.held.poll() ?: return false
        pool.release(entry, true)
        return true
    }

    @Operation fun stats(): String = pool.getStats(ROUTE).let { "leased=${it.leased} available=${it.available} pending=${it.pending}" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // Two waiters, then one release: exactly one of them is served.
            addCustomScenario {
                initial { actor(RouteSegmentedConnPoolTest::lease) }
                parallel {
                    thread { actor(RouteSegmentedConnPoolTest::lease) }
                    thread { actor(RouteSegmentedConnPoolTest::lease) }
                }
                post { actor(RouteSegmentedConnPoolTest::releaseOne); actor(RouteSegmentedConnPoolTest::stats) }
            }
            // A release followed by a lease in one thread, against a lease in the other.
            addCustomScenario {
                initial { actor(RouteSegmentedConnPoolTest::lease) }
                parallel {
                    thread { actor(RouteSegmentedConnPoolTest::releaseOne); actor(RouteSegmentedConnPoolTest::lease) }
                    thread { actor(RouteSegmentedConnPoolTest::lease) }
                }
                post { actor(RouteSegmentedConnPoolTest::stats) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisers (Deadline, TimeValue, the executors) must not run for the first time
            // inside a checked execution.
            val warmUp = RouteSegmentedConnPoolTest()
            warmUp.lease(); warmUp.lease(); warmUp.releaseOne(); warmUp.releaseOne(); warmUp.lease(); warmUp.stats()
        }
    }
}

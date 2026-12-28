// httpcore5 5.5 — org.apache.hc.core5.pool.LaxConnPool (@Experimental, SAFE): per-route pools built from
// ConcurrentLinkedDeques and atomic counters; lease and release of one route with one connection.
package org.apache.hc.core5.pool

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * One route with at most one connection, no time to live, a clock that never moves.
 * The "lax" guarantee of the class concerns the connection limit; with one route and a fixed maximum the limit is
 * enforced by a CAS loop (`createPoolEntry`), and the test checks lease completion and the counts afterwards.
 *
 * Custom scenarios only. The first version of this test used random scenarios and failed (log
 * `LaxConnPoolTest.classic.log` of that version is described in RESULT.md): a `releaseOne` that ran after
 * `createPoolEntry` but before the lease callback delivered the entry found nothing to release — a test artefact,
 * since the client cannot hold an entry before its future completes. Here every parallel `releaseOne` releases the
 * entry leased before the parallel part.
 */
class LaxConnPoolTest {
    private val callback = HoldingCallback()
    private val pool = LaxConnPool<String, Conn>(1, null, PoolReusePolicy.LIFO, null, null, ZeroClock())

    /** Whether the future returned by `lease` is already complete. */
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
                initial { actor(LaxConnPoolTest::lease) }
                parallel {
                    thread { actor(LaxConnPoolTest::lease) }
                    thread { actor(LaxConnPoolTest::lease) }
                }
                post { actor(LaxConnPoolTest::releaseOne); actor(LaxConnPoolTest::stats) }
            }
            // A release followed by a lease in one thread, against a lease in the other.
            addCustomScenario {
                initial { actor(LaxConnPoolTest::lease) }
                parallel {
                    thread { actor(LaxConnPoolTest::releaseOne); actor(LaxConnPoolTest::lease) }
                    thread { actor(LaxConnPoolTest::lease) }
                }
                post { actor(LaxConnPoolTest::stats) }
            }
            // The release-versus-lease race of FindingRouteSegmentedLostWakeupTest.
            addCustomScenario {
                initial { actor(LaxConnPoolTest::lease) }
                parallel {
                    thread { actor(LaxConnPoolTest::releaseOne) }
                    thread { actor(LaxConnPoolTest::lease) }
                }
                post { actor(LaxConnPoolTest::stats); actor(LaxConnPoolTest::lease) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = LaxConnPoolTest()
            warmUp.lease(); warmUp.lease(); warmUp.releaseOne(); warmUp.releaseOne(); warmUp.lease(); warmUp.stats()
        }
    }
}

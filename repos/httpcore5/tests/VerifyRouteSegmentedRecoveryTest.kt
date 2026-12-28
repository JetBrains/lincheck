// Verifier's test for F1 (httpcore5 5.5, RouteSegmentedConnPool): the race of FindingRouteSegmentedLostWakeupTest,
// with a longer after part that shows what serves the stranded waiter later. After the race the waiter's future is
// not done; a later lease takes the idle connection, and only that lease's release hands a connection to the waiter
// (handOffToCompatibleWaiter, RouteSegmentedConnPool.java:429, 710-719).
package org.apache.hc.core5.pool

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Future

class VerifyRouteSegmentedRecoveryTest {
    private val callback = HoldingCallback()
    private val pool = RouteSegmentedConnPool<String, Conn>(
        1, 1, null, PoolReusePolicy.LIFO, NoopDisposal(), null, ZeroClock())
    private val futures = ConcurrentLinkedQueue<Future<PoolEntry<String, Conn>>>()

    /** Leases with no request timeout; whether the returned future is already complete. */
    @Operation fun lease(): Boolean {
        val f = pool.lease(ROUTE, null, null, callback)
        futures.add(f)
        return f.isDone
    }

    @Operation fun releaseOne(): Boolean {
        val entry = callback.held.poll() ?: return false
        pool.release(entry, true)
        return true
    }

    @Operation fun stats(): String = pool.getStats(ROUTE).let { "leased=${it.leased} available=${it.available} pending=${it.pending}" }

    /** The state of every lease future so far, in the order of the leases. */
    @Operation fun futuresDone(): String = futures.joinToString(",") { if (it.isDone) "done" else "waiting" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(VerifyRouteSegmentedRecoveryTest::lease) }
                parallel {
                    thread { actor(VerifyRouteSegmentedRecoveryTest::releaseOne) }
                    thread { actor(VerifyRouteSegmentedRecoveryTest::lease) }
                }
                post {
                    actor(VerifyRouteSegmentedRecoveryTest::stats)
                    actor(VerifyRouteSegmentedRecoveryTest::futuresDone)
                    actor(VerifyRouteSegmentedRecoveryTest::lease)
                    actor(VerifyRouteSegmentedRecoveryTest::releaseOne)
                    actor(VerifyRouteSegmentedRecoveryTest::stats)
                    actor(VerifyRouteSegmentedRecoveryTest::futuresDone)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = VerifyRouteSegmentedRecoveryTest()
            warmUp.lease(); warmUp.lease(); warmUp.releaseOne(); warmUp.releaseOne(); warmUp.lease()
            warmUp.stats(); warmUp.futuresDone()
        }
    }
}

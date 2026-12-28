// comet-ml/opik@25d8c05d — FreshSnapshot.keepFresh() revives a value that a concurrent fresh() already reported stale.
//
// keepFresh() reads the clock once, before its compare-and-set loop (FreshSnapshot.java:50), and judges freshness
// against that earlier time inside the loop (line 51). Between the two, the clock moves past the value's freshness
// window and another thread's fresh() reports it stale (lines 61-66); keepFresh() then installs the value again,
// stamped with its earlier time, and the next fresh() returns it. keepFresh()'s Javadoc: "A stale value stays stale,
// so a pod that becomes leader again doesn't revive an old one" (lines 46-47).
//
// Refresh interval 1 s: a value taken at t is fresh while the clock is at most t + 2 s.
// Before: set(1) at t=0, clock advanced to t=2 (still fresh). Thread 1: keepFresh(). Thread 2: advance the clock to
// t=3, fresh(). After: fresh().
// Every order of the three parallel steps gives either thread 2 fresh()=1 (keepFresh first, at t=2) or the final
// fresh()=null (keepFresh at t=3 finds the value stale); the run gives thread 2 null and then the final read 1.
package com.comet.opik.domain.ailabels

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.function.Supplier

class FindingFreshSnapshotKeepFreshTest {
    private val clock = ManualClock()
    private val snapshot = FreshSnapshot<Long>(clock, Supplier { Duration.ofSeconds(1) })

    @Operation fun advance(s: Int) = clock.advance(s)
    @Operation fun set(v: Int) = snapshot.set(v.toLong())
    @Operation fun keepFresh() = snapshot.keepFresh()
    @Operation fun fresh(): Long? = snapshot.fresh().orElse(null)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                initial {
                    actor(FindingFreshSnapshotKeepFreshTest::set, 1)
                    actor(FindingFreshSnapshotKeepFreshTest::advance, 2)
                }
                parallel {
                    thread { actor(FindingFreshSnapshotKeepFreshTest::keepFresh) }
                    thread {
                        actor(FindingFreshSnapshotKeepFreshTest::advance, 1)
                        actor(FindingFreshSnapshotKeepFreshTest::fresh)
                    }
                }
                post { actor(FindingFreshSnapshotKeepFreshTest::fresh) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

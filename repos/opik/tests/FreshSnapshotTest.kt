// comet-ml/opik@25d8c05d — com.comet.opik.domain.ailabels.FreshSnapshot, the "latest value while fresh" holder behind
// the per-pod ai-labels gauges (FreshSnapshot.java): one AtomicReference<Taken(value, at)>, replaced by set() (plain
// set), update() (updateAndGet, the clock read inside the update function) and keepFresh() (updateAndGet, the clock
// read once before it), read by fresh() and latest().
//
// Promises checked (FreshSnapshot.java): "exported only while fresh: taken within two refresh intervals" (lines
// 14-15); update(): "The time is read in the update, so a concurrent update that lands later can't install an older
// one" (line 40); keepFresh(): "Takes the latest value again now, if it is still fresh ... A stale value stays stale"
// (lines 46-47). The checker compares every concurrent run against the operations run one at a time (the test class
// itself is the sequential specification; the clock is part of its state and is advanced by an operation).
// Refresh interval 1 s, so a value is stale once the clock is more than 2 s past the time it was taken.
package com.comet.opik.domain.ailabels

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Supplier
import java.util.function.UnaryOperator

/** A clock the test advances; whole seconds since the epoch. */
class ManualClock : Clock() {
    private val seconds = AtomicLong()
    fun advance(by: Int) { seconds.addAndGet(by.toLong()) }
    override fun instant(): Instant = Instant.ofEpochSecond(seconds.get())
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
}

@Param(name = "seconds", gen = IntGen::class, conf = "1:2")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class FreshSnapshotTest {
    private val clock = ManualClock()
    private val snapshot = FreshSnapshot<Long>(clock, Supplier { Duration.ofSeconds(1) })

    @Operation fun advance(@Param(name = "seconds") s: Int) = clock.advance(s)
    @Operation fun set(@Param(name = "value") v: Int) = snapshot.set(v.toLong())
    @Operation fun update() = snapshot.update(0L, UnaryOperator { it + 1 })
    @Operation fun keepFresh() = snapshot.keepFresh()
    @Operation fun fresh(): Long? = snapshot.fresh().orElse(null)
    @Operation fun latest(): Long? = snapshot.latest()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 2
            // keepFresh() reads the clock (FreshSnapshot.java:50), the other thread sets a new value at a later time,
            // then keepFresh() installs that value with its earlier time (line 51). The value set at t=1 must still be
            // fresh at t=3 (3 is not after 1 + 2 s).
            addCustomScenario {
                initial { actor(FreshSnapshotTest::set, 1) }
                parallel {
                    thread { actor(FreshSnapshotTest::keepFresh) }
                    thread { actor(FreshSnapshotTest::advance, 1); actor(FreshSnapshotTest::set, 2) }
                }
                post { actor(FreshSnapshotTest::advance, 2); actor(FreshSnapshotTest::fresh) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

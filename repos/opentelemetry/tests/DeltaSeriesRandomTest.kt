// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage (DELTA, long sum), one series, random scenarios,
// for the classic checker. The per-series form of DeltaStorageRandomTest: a collection is not promised to be an atomic
// cut across series (C1 in RESULT.md), but for one series every measurement must be reported by exactly one
// collection, and in an order compatible with the operations' real-time order.
// Series b starts unbound; bindAdd binds it during the scenario, after which it is collected by rotation.
// The constructor records 8 and collects once (outside the checked execution), so that the scenarios start in the
// second interval: in IMMUTABLE_DATA the drained handle sits in the pool and the next new series takes it; in
// REUSABLE_DATA the next holder but one reuses the drained map. No operation before the parallel part
// (LINCHECK-OPEN-DEFECTS L24(b)). collect() returns the sum of series b collected by this call, or -1 for no point.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

abstract class DeltaSeriesRandomBase(mode: MemoryMode) {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.longSum(AggregationTemporality.DELTA, mode)

    init {
        f.storage.recordLong(8, f.attrB, f.ctx)
        f.collect()
    }

    protected fun doAdd(x: Int) = f.storage.recordLong(1L shl x, f.attrB, f.ctx)
    protected fun doBindAdd(x: Int) = f.storage.bind(f.attrB).recordLong(1L shl x, f.ctx)
    protected fun doCollect(): Long = encodeSums(f.collect(), f.attrA)

    protected abstract fun customScenarios(settings: LincheckSettings)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }.also { customScenarios(it) }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

@Param(name = "x", gen = IntGen::class, conf = "0:2")
class DeltaSeriesRandomTest : DeltaSeriesRandomBase(MemoryMode.IMMUTABLE_DATA) {
    @Operation fun add(@Param(name = "x") x: Int) = doAdd(x)
    @Operation fun bindAdd(@Param(name = "x") x: Int) = doBindAdd(x)
    @Operation(nonParallelGroup = "collector") fun collect(): Long = doCollect()

    override fun customScenarios(settings: LincheckSettings) {
        settings.scenarioGeneration {
            // The new series (taking the pooled handle) and its bind race a collection.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaSeriesRandomTest::add, 0) }
                    thread { actor(DeltaSeriesRandomTest::bindAdd, 1) }
                    thread { actor(DeltaSeriesRandomTest::collect) }
                }
                post { actor(DeltaSeriesRandomTest::collect) }
            }
            // Unbound, then bound recording against two collections.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaSeriesRandomTest::add, 0); actor(DeltaSeriesRandomTest::bindAdd, 1) }
                    thread { actor(DeltaSeriesRandomTest::collect); actor(DeltaSeriesRandomTest::collect) }
                }
                post { actor(DeltaSeriesRandomTest::collect) }
            }
        }
    }
}

@Param(name = "x", gen = IntGen::class, conf = "0:2")
class DeltaSeriesReusableRandomTest : DeltaSeriesRandomBase(MemoryMode.REUSABLE_DATA) {
    @Operation fun add(@Param(name = "x") x: Int) = doAdd(x)
    @Operation fun bindAdd(@Param(name = "x") x: Int) = doBindAdd(x)
    @Operation(nonParallelGroup = "collector") fun collect(): Long = doCollect()

    override fun customScenarios(settings: LincheckSettings) {
        settings.scenarioGeneration {
            addCustomScenario {
                parallel {
                    thread { actor(DeltaSeriesReusableRandomTest::add, 0) }
                    thread { actor(DeltaSeriesReusableRandomTest::bindAdd, 1) }
                    thread { actor(DeltaSeriesReusableRandomTest::collect) }
                }
                post { actor(DeltaSeriesReusableRandomTest::collect) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(DeltaSeriesReusableRandomTest::add, 0); actor(DeltaSeriesReusableRandomTest::bindAdd, 1) }
                    thread { actor(DeltaSeriesReusableRandomTest::collect); actor(DeltaSeriesReusableRandomTest::collect) }
                }
                post { actor(DeltaSeriesReusableRandomTest::collect) }
            }
        }
    }
}

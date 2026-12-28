// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage (DELTA, long sum) with random scenarios, for the
// classic checker only (the event-structure checker did not finish one custom scenario of DeltaStorageTest).
// Operations as in DeltaStorageTest; a measurement is 2^x so that every sum names the measurements in it.
// No operation before the parallel part (a collect() there would stop the classic checker after one invocation,
// LINCHECK-OPEN-DEFECTS L24(b)); the REUSABLE_DATA class collects once in its constructor instead.
// One more custom scenario with three threads: a new series and a bind of the same series race a collection.
// Result: the classic run failed in a random scenario because this sequential specification asks for more than the
// storage promises: it treats a collection as an atomic cut across series, but bound series are cut later, at their
// own rotation (collectBound), than unbound series (the holder swap). See RESULT.md, C1 (BY-DESIGN). The per-series
// version of this test is DeltaSeriesRandomTest.kt; DeltaStorageReusableRandomTest has the same over-strong
// specification and was not run.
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

abstract class DeltaStorageRandomBase(mode: MemoryMode) {
    init { StorageFixture.warmUp() }

    protected val f = StorageFixture.longSum(AggregationTemporality.DELTA, mode)
    private val boundA: BoundStorageHandle = f.storage.bind(f.attrA)

    protected fun doAdd(key: Int, x: Int) = f.storage.recordLong(1L shl x, if (key == 0) f.attrA else f.attrB, f.ctx)
    protected fun doAddBound(x: Int) = boundA.recordLong(1L shl x, f.ctx)
    protected fun doBindAdd(x: Int) = f.storage.bind(f.attrB).recordLong(1L shl x, f.ctx)
    protected fun doCollect(): String = renderSums(f.collect(), f.attrA)

    protected abstract fun threeThreadScenario(settings: LincheckSettings)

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
    }.also { threeThreadScenario(it) }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

@Param(name = "key", gen = IntGen::class, conf = "0:1")
@Param(name = "x", gen = IntGen::class, conf = "0:3")
class DeltaStorageRandomTest : DeltaStorageRandomBase(MemoryMode.IMMUTABLE_DATA) {
    @Operation fun add(@Param(name = "key") key: Int, @Param(name = "x") x: Int) = doAdd(key, x)
    @Operation fun addBound(@Param(name = "x") x: Int) = doAddBound(x)
    @Operation fun bindAdd(@Param(name = "x") x: Int) = doBindAdd(x)
    @Operation(nonParallelGroup = "collector") fun collect(): String = doCollect()

    override fun threeThreadScenario(settings: LincheckSettings) {
        settings.scenarioGeneration {
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageRandomTest::add, 1, 0) }
                    thread { actor(DeltaStorageRandomTest::bindAdd, 1) }
                    thread { actor(DeltaStorageRandomTest::collect) }
                }
                post { actor(DeltaStorageRandomTest::collect) }
            }
        }
    }
}

@Param(name = "key", gen = IntGen::class, conf = "0:1")
@Param(name = "x", gen = IntGen::class, conf = "0:3")
class DeltaStorageReusableRandomTest : DeltaStorageRandomBase(MemoryMode.REUSABLE_DATA) {
    init {
        // Interval 1, outside the checked execution (see DeltaStorageReusableTest).
        f.storage.recordLong(1L shl 3, f.attrB, f.ctx)
        f.collect()
    }

    @Operation fun add(@Param(name = "key") key: Int, @Param(name = "x") x: Int) = doAdd(key, x)
    @Operation fun addBound(@Param(name = "x") x: Int) = doAddBound(x)
    @Operation fun bindAdd(@Param(name = "x") x: Int) = doBindAdd(x)
    @Operation(nonParallelGroup = "collector") fun collect(): String = doCollect()

    override fun threeThreadScenario(settings: LincheckSettings) {
        settings.scenarioGeneration {
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageReusableRandomTest::add, 1, 0) }
                    thread { actor(DeltaStorageReusableRandomTest::bindAdd, 1) }
                    thread { actor(DeltaStorageReusableRandomTest::collect) }
                }
                post { actor(DeltaStorageReusableRandomTest::collect) }
            }
        }
    }
}

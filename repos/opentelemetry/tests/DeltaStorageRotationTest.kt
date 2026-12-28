// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage (DELTA, IMMUTABLE_DATA, long sum): a cut-down
// version of DeltaStorageTest for the event-structure checker, which did not finish one scenario of
// DeltaStorageTest within 180 s (sc and jmm). Scenario 1 targets the only plain field of the protocol:
// DeltaAggregatorHandle.handle (DeltaSynchronousMetricStorage.java:465), which collectBound replaces while the series
// is locked (line 366) and which recorders read after acquiring the per-series state (lines 500-504).
// collect() returns 100 * (sum of series a) + (sum of series b), or -1 when there is no data point.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DeltaStorageRotationTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.longSum(AggregationTemporality.DELTA, MemoryMode.IMMUTABLE_DATA)
    private val boundA: BoundStorageHandle = f.storage.bind(f.attrA)

    @Operation fun add(key: Int, x: Int) = f.storage.recordLong(x.toLong(), if (key == 0) f.attrA else f.attrB, f.ctx)
    @Operation fun addBound(x: Int) = boundA.recordLong(x.toLong(), f.ctx)
    @Operation(nonParallelGroup = "collector")
    fun collect(): Long = encodeSums(f.collect(), f.attrA)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            // 1. Bound recording against the rotation of the bound series' accumulator (D3 of DeltaStorageTest).
            addCustomScenario {
                initial { actor(DeltaStorageRotationTest::addBound, 1) }
                parallel {
                    thread { actor(DeltaStorageRotationTest::addBound, 2) }
                    thread { actor(DeltaStorageRotationTest::collect) }
                }
                post { actor(DeltaStorageRotationTest::collect) }
            }
            // 2. Unbound recording into an existing series against the holder swap (D1 of DeltaStorageTest).
            addCustomScenario {
                initial { actor(DeltaStorageRotationTest::add, 1, 1) }
                parallel {
                    thread { actor(DeltaStorageRotationTest::add, 1, 2) }
                    thread { actor(DeltaStorageRotationTest::collect) }
                }
                post { actor(DeltaStorageRotationTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

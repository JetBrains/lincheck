// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage, DELTA temporality, REUSABLE_DATA memory mode.
// Same protocol as DeltaStorageTest, but the storage ping-pongs between two handle maps: the holder installed by
// collection N reuses the map drained by collection N-1, whose handles were reset in place, and bound handles are
// copied into it (DeltaSynchronousMetricStorage.java:234-244, 329-331). The constructor records 1 into series b and
// collects once, so the scenarios start in the second interval: the parallel collection installs a holder over the
// map that the constructor's collection drained (with series b's reset handle in it). The first version had that
// collection in the initial part of the scenarios, where the classic checker stops after one invocation when a loop
// of >= 10 iterations runs (LINCHECK-OPEN-DEFECTS L24(b); ConcurrentHashMap.forEach visits 16 bins); its log is
// out/logs/v1-init-collect/.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DeltaStorageReusableTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.longSum(AggregationTemporality.DELTA, MemoryMode.REUSABLE_DATA)
    private val boundA: BoundStorageHandle = f.storage.bind(f.attrA)

    init {
        // Interval 1, outside the checked execution: series b gets a handle in the first map, which is drained.
        f.storage.recordLong(1, f.attrB, f.ctx)
        f.collect()
    }

    @Operation fun add(key: Int, x: Int) = f.storage.recordLong(x.toLong(), if (key == 0) f.attrA else f.attrB, f.ctx)
    @Operation fun addBound(x: Int) = boundA.recordLong(x.toLong(), f.ctx)
    @Operation fun bindAdd(x: Int) = f.storage.bind(f.attrB).recordLong(x.toLong(), f.ctx)
    @Operation(nonParallelGroup = "collector")
    fun collect(): String = renderSums(f.collect(), f.attrA)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 400
            // R1. Series b is recorded into (a new handle in the second map) while the collection installs the
            //     first map again; the second recording may land in b's reused handle.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageReusableTest::add, 1, 2); actor(DeltaStorageReusableTest::add, 1, 4) }
                    thread { actor(DeltaStorageReusableTest::collect) }
                }
                post { actor(DeltaStorageReusableTest::collect); actor(DeltaStorageReusableTest::collect) }
            }
            // R2. Series b is bound while the collection copies the bound handles into the reused map, which
            //     holds b's old unbound handle.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageReusableTest::bindAdd, 4); actor(DeltaStorageReusableTest::add, 1, 8) }
                    thread { actor(DeltaStorageReusableTest::collect) }
                }
                post { actor(DeltaStorageReusableTest::collect); actor(DeltaStorageReusableTest::collect) }
            }
            // R3. The bound series a through the unbound path and through its bound handle against one collection.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageReusableTest::add, 0, 2); actor(DeltaStorageReusableTest::addBound, 4) }
                    thread { actor(DeltaStorageReusableTest::collect) }
                }
                post { actor(DeltaStorageReusableTest::collect); actor(DeltaStorageReusableTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

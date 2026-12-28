// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage, DELTA temporality, IMMUTABLE_DATA memory mode
// (the default), long sum aggregation. Recording threads count themselves in and out of the current
// AggregatorHolder (newSeriesGate) and of each series (DeltaAggregatorHandle.state); collect() locks the holder,
// installs a fresh one, waits for in-flight recorders, drains every series and returns drained handles to a pool;
// bound series are carried into the new holder and collected by rotating their accumulator.
// The test checks that no measurement is lost or counted twice: every collect() must return exactly the
// measurements of some prefix of a linearization since the previous collect().
// The first version (3 scenarios with two operations per thread and two collections, 3000 invocations each) timed out
// at 150 s in scenario 1 under all three checkers (out/logs/v1-3000inv/); this one has one operation per thread
// (two in D5) and 400 invocations per scenario.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DeltaStorageTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.longSum(AggregationTemporality.DELTA, MemoryMode.IMMUTABLE_DATA)

    // Series a is bound before the test (the incubating bound-instrument API: ExtendedLongCounter.bind),
    // so it lives in every holder and is collected by rotation (DeltaSynchronousMetricStorage.collectBound).
    private val boundA: BoundStorageHandle = f.storage.bind(f.attrA)

    /** Unbound recording (LongCounter.add(x, attributes)) into series a (key 0) or b (key 1). */
    @Operation fun add(key: Int, x: Int) = f.storage.recordLong(x.toLong(), if (key == 0) f.attrA else f.attrB, f.ctx)

    /** Recording through the handle bound in the constructor (series a). */
    @Operation fun addBound(x: Int) = boundA.recordLong(x.toLong(), f.ctx)

    /** Binds series b now and records through the new bound handle. */
    @Operation fun bindAdd(x: Int) = f.storage.bind(f.attrB).recordLong(x.toLong(), f.ctx)

    /** One collection of the reader; collections are sequential (SdkMeter.collectAll holds collectLock). */
    @Operation(nonParallelGroup = "collector")
    fun collect(): String = renderSums(f.collect(), f.attrA)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 400
            // D1. An existing unbound series is recorded into while a collection swaps the holder.
            addCustomScenario {
                initial { actor(DeltaStorageTest::add, 1, 1) }
                parallel {
                    thread { actor(DeltaStorageTest::add, 1, 2) }
                    thread { actor(DeltaStorageTest::collect) }
                }
                post { actor(DeltaStorageTest::collect) }
            }
            // D2. A new series is created while a collection runs.
            addCustomScenario {
                parallel {
                    thread { actor(DeltaStorageTest::add, 1, 1) }
                    thread { actor(DeltaStorageTest::collect) }
                }
                post { actor(DeltaStorageTest::collect) }
            }
            // D3. A bound series is recorded into through its bound handle while a collection rotates its
            //     accumulator.
            addCustomScenario {
                initial { actor(DeltaStorageTest::addBound, 1) }
                parallel {
                    thread { actor(DeltaStorageTest::addBound, 2) }
                    thread { actor(DeltaStorageTest::collect) }
                }
                post { actor(DeltaStorageTest::collect) }
            }
            // D4. Series b is bound while a collection drains its unbound handle and returns it to the pool;
            //     the bind may take that handle from the pool.
            addCustomScenario {
                initial { actor(DeltaStorageTest::add, 1, 1) }
                parallel {
                    thread { actor(DeltaStorageTest::bindAdd, 2) }
                    thread { actor(DeltaStorageTest::collect) }
                }
                post { actor(DeltaStorageTest::collect) }
            }
            // D5. The bound series a through the unbound path, twice, against one collection.
            addCustomScenario {
                initial { actor(DeltaStorageTest::addBound, 1) }
                parallel {
                    thread { actor(DeltaStorageTest::add, 0, 2); actor(DeltaStorageTest::add, 0, 4) }
                    thread { actor(DeltaStorageTest::collect) }
                }
                post { actor(DeltaStorageTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// OpenTelemetry Java SDK 1.68.0 — DeltaSynchronousMetricStorage (DELTA, IMMUTABLE_DATA, long sum): one collection
// reports a thread's later measurement (bound series a) but not its earlier one (unbound series b), which goes to the
// next collection. The minimized scenario of DeltaStorageRandomTest's classic failure (Lincheck's own minimization,
// out/logs/io.opentelemetry.sdk.metrics.internal.state.DeltaStorageRandomTest.classic.log), with a final collect()
// added to show that b's measurement is delayed, not lost. Classified BY-DESIGN in RESULT.md (C1): nothing promises
// that a collection is an atomic cut across series. Written for the verifier; not run (hunt-* budget).
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDeltaCrossSeriesCutTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.longSum(AggregationTemporality.DELTA, MemoryMode.IMMUTABLE_DATA)
    private val boundA: BoundStorageHandle = f.storage.bind(f.attrA)

    /** LongCounter.add(1, {series=b}): unbound, new series. */
    @Operation fun addB() = f.storage.recordLong(1, f.attrB, f.ctx)

    /** BoundLongCounter.add(1) on {series=a}, bound before the test. */
    @Operation fun addBoundA() = boundA.recordLong(1, f.ctx)

    @Operation(nonParallelGroup = "collector")
    fun collect(): String = renderSums(f.collect(), f.attrA)

    // Expected (atomic cut): the first collect() returns "-", "a=0 b=1" or "a=1 b=1".
    // Observed by DeltaStorageRandomTest: "a=1 b=0"; the post-part collect() then returns "a=0 b=1".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDeltaCrossSeriesCutTest::collect) }
                    thread { actor(FindingDeltaCrossSeriesCutTest::addB); actor(FindingDeltaCrossSeriesCutTest::addBoundA) }
                }
                post { actor(FindingDeltaCrossSeriesCutTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// OpenTelemetry Java SDK 1.68.0 — CumulativeSynchronousMetricStorage + DoubleExplicitBucketHistogramAggregator.Handle:
// a cut-down version of CumulativeHistogramTest for the event-structure checker, which did not finish its first
// scenario within 180 s (sc and jmm). No collection after the parallel part: a cumulative point that mixes parts of
// a recording (count without its sum, a bucket without its count, min/max without the count) shows in the parallel
// collect() alone. collect() returns the point encoded as in encodeHistogram, or -1 when there is no point.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class CumulativeHistogramProbeTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.histogram(AggregationTemporality.CUMULATIVE, MemoryMode.IMMUTABLE_DATA)

    @Operation fun record(x: Int) = f.storage.recordDouble(x.toDouble(), f.attrA, f.ctx)

    @Operation(nonParallelGroup = "collector")
    fun collect(): Long = encodeHistogram(f.collect())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            // 1. One recording into an existing series against one collection (H1 without the post part).
            addCustomScenario {
                initial { actor(CumulativeHistogramProbeTest::record, 1) }
                parallel {
                    thread { actor(CumulativeHistogramProbeTest::record, 7) }
                    thread { actor(CumulativeHistogramProbeTest::collect) }
                }
            }
            // 2. Two recordings in a row against one collection (H3 without the post part).
            addCustomScenario {
                initial { actor(CumulativeHistogramProbeTest::record, 1) }
                parallel {
                    thread { actor(CumulativeHistogramProbeTest::record, 2); actor(CumulativeHistogramProbeTest::record, 8) }
                    thread { actor(CumulativeHistogramProbeTest::collect) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

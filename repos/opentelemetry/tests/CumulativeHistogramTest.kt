// OpenTelemetry Java SDK 1.68.0 — CumulativeSynchronousMetricStorage with the explicit-bucket histogram
// aggregator (DoubleExplicitBucketHistogramAggregator.Handle). In CUMULATIVE temporality nothing gates the
// recorders: collect() aggregates every handle while recordings continue. The handle coordinates the two with a
// striped "started" counter whose sign bit means "collect in progress" (DoubleExplicitBucketHistogramAggregator.java
// 100-115, 196-226, 252-330): the collector flips the bit, waits until the bucket counts reach the number of started
// recordings, snapshots count/sum/min/max, and clears the bit. The test checks that every collected point is the
// snapshot of a set of whole recordings (count, sum, min, max and bucket counts agree) and that a recording that
// returned before a collect() started is in it.
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class CumulativeHistogramTest {
    init { StorageFixture.warmUp() }

    private val f = StorageFixture.histogram(AggregationTemporality.CUMULATIVE, MemoryMode.IMMUTABLE_DATA)

    /** DoubleHistogram.record(x, attributes) into the single series; boundary 4.0. */
    @Operation fun record(x: Int) = f.storage.recordDouble(x.toDouble(), f.attrA, f.ctx)

    @Operation(nonParallelGroup = "collector")
    fun collect(): Long = encodeHistogram(f.collect())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // H1. One recorder into an existing series against one collection.
            addCustomScenario {
                initial { actor(CumulativeHistogramTest::record, 1) }
                parallel {
                    thread { actor(CumulativeHistogramTest::record, 7) }
                    thread { actor(CumulativeHistogramTest::collect) }
                }
                post { actor(CumulativeHistogramTest::collect) }
            }
            // H2. The series is created while a collection runs.
            addCustomScenario {
                parallel {
                    thread { actor(CumulativeHistogramTest::record, 5) }
                    thread { actor(CumulativeHistogramTest::collect) }
                }
                post { actor(CumulativeHistogramTest::collect) }
            }
            // H3. Two recordings in a row against one collection: the collection must see neither, the first, or
            //     both, and never a half of one.
            addCustomScenario {
                initial { actor(CumulativeHistogramTest::record, 1) }
                parallel {
                    thread { actor(CumulativeHistogramTest::record, 2); actor(CumulativeHistogramTest::record, 8) }
                    thread { actor(CumulativeHistogramTest::collect) }
                }
                post { actor(CumulativeHistogramTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

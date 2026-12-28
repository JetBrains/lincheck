// prometheus/client_java 1.10.0 — Buffer, the observation/collection handoff behind Summary and Histogram:
// a collection racing with observations returns a consistent snapshot (the count matches the sum), and every
// observation appears exactly once, in this collection or in the next one.
// The client below is Summary.DataPoint (Summary.java:183-245) without quantiles and exemplars, so that a
// collection costs Buffer.run plus two adder sums instead of a whole Summary.collect() (SummaryBufferTest timed out).
// In the library's package because Buffer is package-private.
package io.prometheus.metrics.core.metrics

import io.prometheus.metrics.model.snapshots.GaugeSnapshot
import io.prometheus.metrics.model.snapshots.Labels
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.DoubleAdder
import java.util.concurrent.atomic.LongAdder

/** The use of [Buffer] by Summary.DataPoint: observe = sum.add, count.increment; collect waits for the count. */
class SummaryLikePoint {
    private val count = LongAdder()
    private val sum = DoubleAdder()
    private val buffer = Buffer()
    private val result = GaugeSnapshot.GaugeDataPointSnapshot(0.0, Labels.EMPTY, null)

    fun observe(value: Double) {
        if (!buffer.append(value)) {
            buffer.observeDirect { doObserve(value) }
        }
    }

    // count must be incremented last, because collect() takes the count as the number of completed observations.
    private fun doObserve(amount: Double) {
        sum.add(amount)
        count.increment()
    }

    /** "n=<count> sum=<sum>" read inside the collection, as Summary.DataPoint.collect does. */
    fun collect(): String {
        var seen = ""
        buffer.run<GaugeSnapshot.GaugeDataPointSnapshot>(
            { expectedCount -> count.sum() == expectedCount },
            {
                seen = "n=" + count.sum() + " sum=" + sum.sum()
                result
            },
            { v -> doObserve(v) })
        return seen
    }
}

class BufferHandoffTest {
    // Initialises Buffer, the adders and the snapshot classes outside the model checker.
    companion object { init { SummaryLikePoint().apply { observe(1.0); collect() } } }

    private val point = SummaryLikePoint()

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = point.collect()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            // A late observer: its stripe ticket may be taken while the first collection is active and its
            // generation read while the second one is (the path guarded by generationStartCounts, Buffer.java:129).
            addCustomScenario {
                parallel {
                    thread { actor(BufferHandoffTest::collect); actor(BufferHandoffTest::collect) }
                    thread { actor(BufferHandoffTest::observe, 2.0) }
                }
                post { actor(BufferHandoffTest::collect) }
            }
            // Two observations of one thread around a collection: direct, buffered and replayed paths.
            addCustomScenario {
                parallel {
                    thread { actor(BufferHandoffTest::collect) }
                    thread { actor(BufferHandoffTest::observe, 2.0); actor(BufferHandoffTest::observe, 4.0) }
                }
                post { actor(BufferHandoffTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

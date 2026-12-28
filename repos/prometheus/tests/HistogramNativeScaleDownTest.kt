// prometheus/client_java 1.10.0 — Histogram native buckets: an observation that creates a third bucket scales the
// histogram down (Histogram.maybeScaleDown -> Buffer.run -> doubleBucketWidth) while another thread observes a
// value whose bucket index depends on the schema (32.0: index 5 at schema 0, index 3 at schema -1).
// The other observer must either finish before the rescaling or be replayed after it.
import io.prometheus.metrics.core.metrics.Histogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class HistogramNativeScaleDownTest {
    companion object { init { PromWarmUp.ensure() } }

    private val histogram: Histogram = newNativeHistogram()
    private val point = histogram.labelValues("a")

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = describe(histogram)

    // Buckets 3 (8.0) and 4 (16.0) exist; 64.0 (index 6) exceeds the maximum of two buckets.
    // loopIterationsBeforeThreadSwitch raised: a loop of 10 iterations ends the classic exploration early (L24b).
    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopIterationsBeforeThreadSwitch = 40 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                initial {
                    actor(HistogramNativeScaleDownTest::observe, 8.0)
                    actor(HistogramNativeScaleDownTest::observe, 16.0)
                }
                parallel {
                    thread { actor(HistogramNativeScaleDownTest::observe, 64.0) }
                    thread { actor(HistogramNativeScaleDownTest::observe, 32.0) }
                }
                post { actor(HistogramNativeScaleDownTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

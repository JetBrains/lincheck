// prometheus/client_java 1.10.0 — Histogram: while one observation scales the native histogram down
// (maybeScaleDown -> Buffer.run), a concurrent observation is buffered and then replayed by Buffer.run through
// observeFunction = this::doObserve, which drops doObserve's "new bucket created" result. The replayed observation
// creates a third bucket, but nothing scales the histogram down again: it keeps three buckets at schema -1,
// a state no sequential order of the same observations reaches (they all end at schema -2).
// Values are powers of two below 0.5 (negative bucket indexes, never the Integer key 1, GUIDE-RUN2 §6) whose
// frexp loop in findBucketIndex runs at most 9 times; loopIterationsBeforeThreadSwitch is raised anyway, because a
// loop of 10 iterations ends the classic exploration early (addendum B2, defect L24b).
import io.prometheus.metrics.core.metrics.Histogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingHistogramReplaySkipsScaleDownTest {
    companion object { init { PromWarmUp.ensure() } }

    private val histogram: Histogram = newNativeHistogram()
    private val point = histogram.labelValues("a")

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = describe(histogram)

    // Schema 0, at most 2 buckets; 2^-k is bucket -k at schema 0 and floor((1 - k) / 2) at schema -1.
    // 2^-4 and 2^-5 fill buckets -4 and -5 (one bucket, -2, at schema -1); 2^-8 is bucket -8 (-4 at schema -1);
    // 2^-10 is bucket -10 (-5 at schema -1).
    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopIterationsBeforeThreadSwitch = 40 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                initial {
                    actor(FindingHistogramReplaySkipsScaleDownTest::observe, 0.0625)
                    actor(FindingHistogramReplaySkipsScaleDownTest::observe, 0.03125)
                }
                parallel {
                    thread { actor(FindingHistogramReplaySkipsScaleDownTest::observe, 0.00390625) }
                    thread { actor(FindingHistogramReplaySkipsScaleDownTest::observe, 0.0009765625) }
                }
                post { actor(FindingHistogramReplaySkipsScaleDownTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

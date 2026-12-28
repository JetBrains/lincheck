// prometheus/client_java 1.10.0 — Buffer, the observation/collection handoff of Summary and Histogram:
// a collect() racing with observe() returns a consistent snapshot (count matches sum), and every observation
// appears exactly once, in this collection or in the next one.
// Summary without quantiles: an observation is sum.add(v) followed by count.increment().
import io.prometheus.metrics.core.metrics.Summary
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SummaryBufferTest {
    companion object { init { PromWarmUp.ensure() } }

    private val summary: Summary = newSummary()
    private val point = summary.labelValues("a")

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = describe(summary)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            // A late observer: its stripe ticket may be taken while the first collection is active and its
            // generation read while the second one is (the path guarded by generationStartCounts).
            addCustomScenario {
                parallel {
                    thread { actor(SummaryBufferTest::collect); actor(SummaryBufferTest::collect) }
                    thread { actor(SummaryBufferTest::observe, 1.0) }
                }
                post { actor(SummaryBufferTest::collect) }
            }
            // Two observations of one thread around a collection: direct, buffered and replayed paths.
            addCustomScenario {
                parallel {
                    thread { actor(SummaryBufferTest::collect) }
                    thread { actor(SummaryBufferTest::observe, 1.0); actor(SummaryBufferTest::observe, 2.0) }
                }
                post { actor(SummaryBufferTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

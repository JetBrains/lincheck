// prometheus/client_java 1.10.0 — StatefulMetric.getNoLabels() racing clear() on an unlabelled metric:
// inc() can throw NullPointerException, or cache a data point that clear() has removed, so that a later inc()
// is never collected. Known upstream: prometheus/client_java#2751 (open), fix proposed in #2752.
import io.prometheus.metrics.core.metrics.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCounterClearRaceTest {
    companion object { init { PromWarmUp.ensure() } }

    private val counter: Counter = newCounter()

    @Operation fun inc() = counter.inc()
    @Operation fun clear() = counter.clear()
    @Operation fun collect(): String = describe(counter)

    // A fresh counter: the first inc() creates the data point while clear() runs; one more inc() afterwards.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCounterClearRaceTest::inc) }
                    thread { actor(FindingCounterClearRaceTest::clear) }
                }
                post {
                    actor(FindingCounterClearRaceTest::inc)
                    actor(FindingCounterClearRaceTest::collect)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

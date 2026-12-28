// prometheus/client_java 1.10.0 — the second symptom of StatefulMetric.getNoLabels() racing clear():
// the racing inc() caches a data point that clear() has already removed from the map, so a later inc() goes into
// that detached point and collect() reports 0. The racing inc() swallows the NullPointerException of the first
// symptom (FindingCounterClearRaceTest), which then only loses that one increment, a linearizable outcome
// ("inc before clear"); every failure of this test is therefore the detached data point.
// Known upstream: prometheus/client_java#2751 (open), fix proposed in #2752.
import io.prometheus.metrics.core.metrics.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCounterClearOrphanTest {
    companion object { init { PromWarmUp.ensure() } }

    private val counter: Counter = newCounter()

    @Operation fun incIgnoringNpe() {
        try {
            counter.inc()
        } catch (e: NullPointerException) {
            // the first symptom, see FindingCounterClearRaceTest
        }
    }
    @Operation fun clear() = counter.clear()
    @Operation fun inc() = counter.inc()
    @Operation fun collect(): String = describe(counter)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCounterClearOrphanTest::incIgnoringNpe) }
                    thread { actor(FindingCounterClearOrphanTest::clear) }
                }
                post {
                    actor(FindingCounterClearOrphanTest::inc)
                    actor(FindingCounterClearOrphanTest::collect)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

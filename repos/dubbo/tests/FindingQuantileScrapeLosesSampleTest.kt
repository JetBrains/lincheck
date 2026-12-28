// Apache Dubbo 3.3.7 (dubbo-metrics-api) — TimeWindowQuantile: one thread records a sample (`add`) while
// another reads a quantile (`quantile`), as an RPC thread and the metrics scraper do.
//
// Suspicion (plain interleavings, no relaxed memory needed): `quantile` merges the *live* digest of every pane
// (TimeWindowQuantile.java:42-43 -> DubboAbstractTDigest.add(TDigest), line 81 -> DubboMergingDigest.centroids(),
// line 723 -> compress() -> mergeNewValues(true, ..), lines 330-346) without the monitor that
// DubboMergingDigest.add holds while it appends to the temporary buffer (lines 290-299).
// The merge passes `tempUsed.get()` to merge(..) (line 337) and afterwards resets the buffer with
// `tempUsed.set(0); unmergedWeight.set(0)` (lines 340-341); a sample appended in between is dropped.
//
// Only the public API of TimeWindowQuantile is used. The window is one pane that covers every timestamp the wall
// clock can return until 2038 (Integer.MAX_VALUE seconds), so the pane is created once and never reset and the
// values of System.currentTimeMillis() do not influence the execution.
import org.apache.dubbo.metrics.aggregate.TimeWindowQuantile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers happen here, on the plain JVM, before a checker is attached.
private fun warmUpQuantile() {
    val rt = TimeWindowQuantile(100.0, 1, Int.MAX_VALUE)
    rt.add(1.0)
    val first = rt.quantile(1.0)
    rt.add(2.0)
    val second = rt.quantile(1.0)
    println("WARMUP sequential: quantile(1.0) after add(1) = $first, after add(2) = $second")
}

class FindingQuantileScrapeLosesSampleTest {
    private val rt = TimeWindowQuantile(100.0, 1, Int.MAX_VALUE)

    @Operation
    fun add(value: Int) {
        rt.add(value.toDouble())
    }

    // quantile(1.0) is the largest sample recorded so far ("NaN" when there is none)
    @Operation
    fun max(): String = rt.quantile(1.0).toString()

    // Sample 1 is recorded; then sample 2 is recorded while the maximum is read; afterwards the maximum must be 2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingQuantileScrapeLosesSampleTest::add, 1) }
                parallel {
                    thread { actor(FindingQuantileScrapeLosesSampleTest::add, 2) }
                    thread { actor(FindingQuantileScrapeLosesSampleTest::max) }
                }
                post { actor(FindingQuantileScrapeLosesSampleTest::max) }
            }
        }
    }

    @Test fun classic() { warmUpQuantile(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpQuantile(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpQuantile(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

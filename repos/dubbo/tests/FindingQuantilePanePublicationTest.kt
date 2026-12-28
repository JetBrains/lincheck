// Apache Dubbo 3.3.7 (dubbo-metrics-api) — TimeWindowQuantile: two threads record a sample at the moment
// the time window rolls over to the next pane.
//
// The thread that wins `updateLock.tryLock()` runs DigestSlidingWindow.resetPaneTo (TimeWindowQuantile.java:72-76):
//     pane.setStartInMs(startTime);                         // volatile writes (Pane.java:102-103)
//     pane.setValue(new DubboMergingDigest(compression));   // PLAIN write of Pane.value (Pane.java:112)
// The other thread sees the new start time (volatile read, SlidingWindow.java:109), returns the pane without
// taking the lock and reads Pane.value with a plain read (Pane.java:93). When it gets the new digest through
// that data race, nothing orders the constructor's writes before its reads: the non-final field
// `unmergedWeight` (DubboMergingDigest.java:98) may still be null at DubboMergingDigest.java:298.
//
// `add(t, x)` below is the body of TimeWindowQuantile.add(double) (TimeWindowQuantile.java:50-52) with the clock
// injected: `slidingWindow.currentPane(t)` instead of `slidingWindow.currentPane()`.
// The operations return nothing, so the only way to fail is an exception thrown by the library.
import com.tdunning.math.stats.TDigest
import org.apache.dubbo.metrics.aggregate.SlidingWindow
import org.apache.dubbo.metrics.aggregate.TimeWindowQuantile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers happen here, on the plain JVM, before a checker is attached.
private fun warmUpQuantileWindow() {
    val quantile = TimeWindowQuantile(100.0, 1, 1)
    val window: SlidingWindow<TDigest> = slidingWindowOf(quantile)
    window.currentPane(0L).getValue().add(1.0)
    window.currentPane(1000L).getValue().add(2.0)
    window.currentPane(1000L).getValue().add(3.0)
}

class FindingQuantilePanePublicationTest {
    // One pane of 1000 ms: every timestamp maps to slot 0; a timestamp of a later second resets that pane.
    private val quantile = TimeWindowQuantile(100.0, 1, 1)
    private val window: SlidingWindow<TDigest> = slidingWindowOf(quantile)

    @Operation
    fun add(timeMillis: Int, value: Int) {
        window.currentPane(timeMillis.toLong()).getValue().add(value.toDouble())
    }

    // The pane of second 0 exists; two threads then record a sample in second 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingQuantilePanePublicationTest::add, 0, 1) }
                parallel {
                    thread { actor(FindingQuantilePanePublicationTest::add, 1000, 2) }
                    thread { actor(FindingQuantilePanePublicationTest::add, 1000, 3) }
                }
            }
        }
    }

    @Test fun classic() { warmUpQuantileWindow(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpQuantileWindow(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpQuantileWindow(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

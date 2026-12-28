// Apache Dubbo 3.3.7 (dubbo-metrics-api) — TimeWindowQuantile: one thread records a sample at the moment the
// time window rolls over to the next pane, another thread reads a quantile.
//
// The recording thread wins `updateLock.tryLock()` and runs DigestSlidingWindow.resetPaneTo
// (TimeWindowQuantile.java:72-76):
//     pane.setStartInMs(startTime);                         // volatile writes (Pane.java:102-103)
//     pane.setValue(new DubboMergingDigest(compression));   // PLAIN write of Pane.value (Pane.java:112)
// The reading thread never takes that lock: SlidingWindow.values(long) (SlidingWindow.java:265-280) reads the
// pane from the AtomicReferenceArray, its start time (volatile) and then Pane.value with a plain read
// (Pane.java:93). When it gets the new digest through that data race, nothing orders the constructor's writes
// before its reads of the digest's non-final fields: `unmergedWeight` (DubboMergingDigest.java:98, read at
// line 331) or `scale` (TDigest.java:45 of t-digest 3.3, read at DubboMergingDigest.java:392) may still be null.
//
// `add(t, x)` is the body of TimeWindowQuantile.add(double) (TimeWindowQuantile.java:50-52) and `quantile(t)` the
// body of TimeWindowQuantile.quantile(double) (lines 39-48), both with the clock injected:
// `slidingWindow.currentPane(t)` / `values(t)` instead of `currentPane()` / `values()`.
// Both operations return nothing, so the only way to fail is an exception thrown by the library.
// (This scenario has no contention on `updateLock`; the two-writer variant, FindingQuantilePanePublicationTest,
// spins in `tryLock()`/`Thread.yield()` and timed out under the event-structure checker.)
import com.tdunning.math.stats.TDigest
import org.apache.dubbo.metrics.aggregate.DubboMergingDigest
import org.apache.dubbo.metrics.aggregate.SlidingWindow
import org.apache.dubbo.metrics.aggregate.TimeWindowQuantile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers happen here, on the plain JVM, before a checker is attached.
private fun warmUpQuantileRead() {
    val quantile = TimeWindowQuantile(100.0, 1, 1)
    val window: SlidingWindow<TDigest> = slidingWindowOf(quantile)
    window.currentPane(0L).getValue().add(1.0)
    readQuantile(window, 0L)
    window.currentPane(1000L).getValue().add(2.0)
    readQuantile(window, 1000L)
}

/** TimeWindowQuantile.quantile(0.5) with `values(timeMillis)` instead of `values()`. */
private fun readQuantile(window: SlidingWindow<TDigest>, timeMillis: Long): Double {
    val mergeDigest: TDigest = DubboMergingDigest(100.0)
    for (digest in window.values(timeMillis)) {
        mergeDigest.add(digest)
    }
    return mergeDigest.quantile(0.5)
}

class FindingQuantileReadDuringRolloverTest {
    // One pane of 1000 ms: every timestamp maps to slot 0; a timestamp of a later second resets that pane.
    private val source = TimeWindowQuantile(100.0, 1, 1)
    private val window: SlidingWindow<TDigest> = slidingWindowOf(source)

    @Operation
    fun add(timeMillis: Int, value: Int) {
        window.currentPane(timeMillis.toLong()).getValue().add(value.toDouble())
    }

    @Operation
    fun quantile(timeMillis: Int) {
        readQuantile(window, timeMillis.toLong())
    }

    // The pane of second 0 exists; in second 1 one thread records a sample while another reads a quantile.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingQuantileReadDuringRolloverTest::add, 0, 1) }
                parallel {
                    thread { actor(FindingQuantileReadDuringRolloverTest::add, 1000, 2) }
                    thread { actor(FindingQuantileReadDuringRolloverTest::quantile, 1000) }
                }
            }
        }
    }

    @Test fun classic() { warmUpQuantileRead(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpQuantileRead(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpQuantileRead(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * The outcome set of the same program: what the recording thread and the reading thread did
 * ("ok" / the quantile, or the exception that was thrown).
 * Prints the histogram and whether the exploration was exhaustive; fails when some execution threw.
 */
class QuantileReadDuringRolloverLitmusTest {
    private fun run(model: Model): Exploration<String> = explore(model, invocations = 20_000) {
        val quantile = TimeWindowQuantile(100.0, 1, 1)
        val window: SlidingWindow<TDigest> = slidingWindowOf(quantile)
        window.currentPane(0L).getValue().add(1.0)
        var r1 = "none"
        var r2 = "none"
        val t1 = kotlin.concurrent.thread {
            r1 = try { window.currentPane(1000L).getValue().add(2.0); "ok" } catch (e: RuntimeException) { e.javaClass.simpleName }
        }
        val t2 = kotlin.concurrent.thread {
            r2 = try { readQuantile(window, 1000L).toString() } catch (e: RuntimeException) { e.javaClass.simpleName }
        }
        t1.join(); t2.join()
        "$r1 $r2"
    }

    private fun report(model: Model) {
        warmUpQuantileRead()
        val e = run(model)
        println("MODEL $model")
        println(e)
        println(e.stats)
        check(e.failure == null) { "the model checker reported a failure" }
        check(e.exceptions.isEmpty()) { "the block threw: ${e.exceptions}" }
        val threw = e.distinctValues.filter { "Exception" in it || "Error" in it }
        check(threw.isEmpty()) { "an operation threw under $model: $threw" }
    }

    @Test fun sc() = report(Model.SC)
    @Test fun jmm() = report(Model.JMM)
}

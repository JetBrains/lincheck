// Apache Dubbo 3.3.7 (dubbo-metrics-api) — TimeWindowCounter: two threads count one event each at the moment
// the time window rolls over to the next pane; afterwards the counter is read.
//
// Suspicion (plain interleavings, no relaxed memory needed), SlidingWindow.currentPane(long), SlidingWindow.java:95-130:
//  (1) a thread that has read the old start time (line 114) takes `updateLock` (line 115) *after* another thread
//      has already reset the pane and released the lock; it does not look at the start time again and resets the
//      pane a second time (line 117), wiping what the first thread counted;
//  (2) LongAdderSlidingWindow.resetPaneTo (TimeWindowCounter.java:84-88) publishes the new start time first
//      (`pane.setStartInMs`) and clears the adder afterwards (`pane.getValue().reset()`); a thread that sees the new
//      start time returns the pane without the lock (line 109-110) and its increment is cleared by the reset.
//
// `increment(t)` is the body of TimeWindowCounter.increment(Long) (TimeWindowCounter.java:57-59) and `get(t)` the
// body of TimeWindowCounter.get() (lines 34-41), both with the clock injected: `currentPane(t)` / `values(t)`
// instead of `currentPane()` / `values()`.
import org.apache.dubbo.metrics.aggregate.SlidingWindow
import org.apache.dubbo.metrics.aggregate.TimeWindowCounter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.LongAdder

// Class loading and static initialisers happen here, on the plain JVM, before a checker is attached.
private fun warmUpCounterWindow() {
    val counter = TimeWindowCounter(1, 1L)
    val window: SlidingWindow<LongAdder> = slidingWindowOf(counter)
    window.currentPane(0L).getValue().add(1L)
    window.currentPane(1000L).getValue().add(1L)
    window.currentPane(1000L).getValue().add(1L)
    var total = 0L
    for (adder in window.values(1000L)) total += adder.sum()
    println("WARMUP sequential: increment(0), increment(1000), increment(1000), get(1000) = $total")
}

class FindingCounterWindowRolloverTest {
    // One pane of 1000 ms: every timestamp maps to slot 0; a timestamp of a later second resets that pane.
    private val counter = TimeWindowCounter(1, 1L)
    private val window: SlidingWindow<LongAdder> = slidingWindowOf(counter)

    @Operation
    fun increment(timeMillis: Int) {
        window.currentPane(timeMillis.toLong()).getValue().add(1L)
    }

    @Operation
    fun get(timeMillis: Int): Long {
        var total = 0L
        for (adder in window.values(timeMillis.toLong())) total += adder.sum()
        return total
    }

    // One event in second 0; two threads count one event each in second 1; the counter of second 1 must be 2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingCounterWindowRolloverTest::increment, 0) }
                parallel {
                    thread { actor(FindingCounterWindowRolloverTest::increment, 1000) }
                    thread { actor(FindingCounterWindowRolloverTest::increment, 1000) }
                }
                post { actor(FindingCounterWindowRolloverTest::get, 1000) }
            }
        }
    }

    @Test fun classic() { warmUpCounterWindow(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpCounterWindow(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpCounterWindow(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// concurrency-limits 0.5.4 — WindowedLimit with a PercentileSampleWindowFactory (p95, room for 16 samples).
// Eight samples of 1 ms are in the window; two threads add one sample each, 2 ms and 3 ms, at the same time;
// then a sample that ends the window passes the window's 95th percentile to the delegate limit.
// Run one after the other: 11 samples {1 ms x 9, 2 ms, 3 ms}, index round(11 * 0.95) - 1 = 9 of the sorted
// samples, 2 ms.
// Suspicion: ImmutablePercentileSampleWindow.addSample writes the sample into the AtomicLongArray it shares
// with every later window *inside* the AtomicReference.updateAndGet function; a thread whose CAS loses has
// already overwritten the winner's slot, so one sample is lost and the other counted twice.
// The maintainer accepted this race as noise in PR #119; the test documents the effect.
// sc/jmm cannot check this test: getTrackedRttNanos() sorts a copy with Arrays.sort, which the event-structure
// checker does not model (its reads see the unsorted copy). Only classic is meaningful here.
import com.netflix.concurrency.limits.limit.WindowedLimit
import com.netflix.concurrency.limits.limit.window.PercentileSampleWindowFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PercentileWindowLostSampleTest {
    private val delegate = RecordingLimit()
    private val limit = WindowedLimit.newBuilder()
        .sampleWindowFactory(PercentileSampleWindowFactory.of(0.95, 16))
        .build(delegate)

    // Samples that end at -10 s + rtt < 0 = the initial nextUpdateTime: they are added, the window is not closed.
    private fun add(rttMillis: Long) = limit.onSample(-10_000_000_000L, rttMillis * 1_000_000L, 1, false)

    // Eight samples, unrolled: no loop in the initial part (defect L24 b).
    @Operation fun prefill() {
        add(1); add(1); add(1); add(1)
        add(1); add(1); add(1); add(1)
    }

    @Operation fun sample(rttMillis: Int) = add(rttMillis.toLong())

    // A 1 ms sample that ends at 1 ms > nextUpdateTime: closes the window (11 samples >= windowSize 10).
    @Operation fun flush(): Long {
        limit.onSample(0L, 1_000_000L, 1, false)
        return delegate.lastRtt
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(PercentileWindowLostSampleTest::prefill) }
                parallel {
                    thread { actor(PercentileWindowLostSampleTest::sample, 2) }
                    thread { actor(PercentileWindowLostSampleTest::sample, 3) }
                }
                post { actor(PercentileWindowLostSampleTest::flush) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// alibaba/Sentinel 1.8.10 — com.alibaba.csp.sentinel.slots.statistic.base.LeapArray (through UnaryLeapArray,
// its LongAdder-bucket subclass): two requests are counted at the moment the sliding window rolls over.
//
// LeapArray.currentWindow(timeMillis), bucket found but older than the current window (LeapArray.java:168-196):
//   } else if (windowStart > old.windowStart()) {            // plain read of WindowWrap.windowStart
//       if (updateLock.tryLock()) {
//           try {
//               return resetWindowTo(old, windowStart);      // no second look at old.windowStart()
//           } finally { updateLock.unlock(); }
//       } else { Thread.yield(); }
// UnaryLeapArray.resetWindowTo (the same two steps as BucketLeapArray, UnaryLeapArray.java:36-37):
//   windowWrap.resetTo(startTime);                            // plain write of WindowWrap.windowStart
//   windowWrap.value().reset();
// and the fast path that takes no lock (LeapArray.java:155-167):
//   } else if (windowStart == old.windowStart()) { return old; }
//
// The operations are ArrayMetric.addPass(1) and ArrayMetric.pass() with the clock (TimeUtil, a background
// thread plus System.currentTimeMillis()) replaced by an explicit, never decreasing time argument.
// One bucket (sampleCount = 1) of 1000 ms, the shape ExceptionCircuitBreaker uses.
// MetricBucket-based arrays (BucketLeapArray, ArrayMetric) are not used: MetricBucket iterates over
// MetricEvent.values(), an array clone, which the resilience4j run of this hunt reports as unreadable for the
// event-structure checker (not re-checked here), and its constructor needs SentinelConfig.
import com.alibaba.csp.sentinel.slots.statistic.base.UnaryLeapArray
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LeapArrayRollOverTest {
    private val window = UnaryLeapArray(1, 1000)

    /** Count one event at the given time. */
    @Operation fun add(time: Int) { window.currentWindow(time.toLong()).value().add(1L) }

    /** The number of events in the sliding window at the given time. */
    @Operation fun sum(time: Int): Long {
        val now = time.toLong()
        window.currentWindow(now)
        var total = 0L
        for (adder in window.values(now)) total += adder.sum()
        return total
    }

    // One event in the window [0, 1000); then two events at time 1000, the first instant of the next window.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(LeapArrayRollOverTest::add, 0) }
                parallel {
                    thread { actor(LeapArrayRollOverTest::add, 1000) }
                    thread { actor(LeapArrayRollOverTest::add, 1000) }
                }
                post { actor(LeapArrayRollOverTest::sum, 1000) }
            }
        }
    }

    private fun warmUp() { add(0); add(1000); sum(1000) }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

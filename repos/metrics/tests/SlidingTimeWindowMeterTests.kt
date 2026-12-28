// dropwizard/metrics 4.2.40 — Meter backed by SlidingTimeWindowMovingAverages (one LongAdder bucket per second).
//
// tickIfNecessary() lets one thread per second win a CAS on `lastTick` (SlidingTimeWindowMovingAverages.java:105)
// and that thread then writes three PLAIN fields without any lock:
//   currentBucketIndex (107), oldestBucketTime (149/152), oldestBucketIndex (158).
// update() reads currentBucketIndex with a plain read (93); cleanOldBuckets() reads the other two (145-157).
//
// Operations:
//   tick(s)               the clock moves on by s seconds and a thread reaches the first statement of
//                         Meter.mark() / Meter.get*Rate(), which is movingAverages.tickIfNecessary()
//                         (Meter.java:69, 81, 87, 103)
//   mark(n)               Meter.mark(n)
//   count()               Meter.getCount()
//   oneMinuteRateAfter(s) the clock moves on by s seconds, then Meter.getOneMinuteRate(); this implementation
//                         returns the number of events in the last 60 one-second buckets
//
// Loops: summing a rate walks 60 buckets and a cleaning pass may walk all 900, so the loop bounds of the
// model checker (10 iterations before a forced switch, 50 before "livelock") are raised.
import com.codahale.metrics.Meter
import com.codahale.metrics.SlidingTimeWindowMovingAverages
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Relaxed-memory candidates on `currentBucketIndex`, within the first 15 minutes of the meter's life
 * (no bucket is cleaned yet, so `currentBucketIndex` is the only field written during the scenario).
 *
 * Scenario 1 (store buffering): thread 1 ticks to second 1 and then reads the count; thread 2 marks one event.
 * `count() == 0` puts the mark after the count, hence after the tick: the event belongs to second 1 and is
 * still inside the one-minute window 59 seconds later.
 *
 * Scenario 2 (read-read incoherence): thread 2 marks 1 and then 2 events while thread 1 ticks.
 * Sequentially the rate 59 seconds later is 0, 2 or 3; it is 1 only if the first mark used the new
 * bucket and the second mark the old one.
 */
class SlidingWindowMeterStaleIndexTest {
    private val clock = ManualClock(0)
    private val averages = SlidingTimeWindowMovingAverages(clock)
    private val meter = Meter(averages, clock)

    @Operation
    fun tick(seconds: Int) {
        clock.advanceSeconds(seconds)
        averages.tickIfNecessary()
    }

    @Operation
    fun mark(n: Int) {
        meter.mark(n.toLong())
    }

    @Operation
    fun count(): Long = meter.getCount()

    @Operation
    fun oneMinuteRateAfter(seconds: Int): Long {
        clock.advanceSeconds(seconds)
        return meter.getOneMinuteRate().toLong()
    }

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 5_000
                loopIterationsBeforeThreadSwitch = 5_000
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(SlidingWindowMeterStaleIndexTest::tick, 1)
                        actor(SlidingWindowMeterStaleIndexTest::count)
                    }
                    thread { actor(SlidingWindowMeterStaleIndexTest::mark, 1) }
                }
                post { actor(SlidingWindowMeterStaleIndexTest::oneMinuteRateAfter, 59) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(SlidingWindowMeterStaleIndexTest::tick, 1) }
                    thread {
                        actor(SlidingWindowMeterStaleIndexTest::mark, 1)
                        actor(SlidingWindowMeterStaleIndexTest::mark, 2)
                    }
                }
                post { actor(SlidingWindowMeterStaleIndexTest::oneMinuteRateAfter, 59) }
            }
        }
    }

    /** Runs every operation once on JUnit's own instance, so that all classes are initialized before the checker starts. */
    private fun warmUp() {
        tick(1)
        mark(1)
        count()
        oneMinuteRateAfter(59)
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * Two ticks whose bodies overlap, within the first 15 minutes (only `currentBucketIndex` is written).
 * The CAS on `lastTick` orders the decisions "I tick second 1" and "I tick second 2", not the bodies:
 * the thread that ticked second 1 may store its bucket index after the thread that ticked second 2.
 * Afterwards the clock shows second 2, an event is marked, and 59 seconds later it has to be inside
 * the one-minute window (expected rate 4 in every sequential order).
 */
class SlidingWindowMeterTickOverlapTest {
    private val clock = ManualClock(0)
    private val averages = SlidingTimeWindowMovingAverages(clock)
    private val meter = Meter(averages, clock)

    @Operation
    fun tick(seconds: Int) {
        clock.advanceSeconds(seconds)
        averages.tickIfNecessary()
    }

    @Operation
    fun mark(n: Int) {
        meter.mark(n.toLong())
    }

    @Operation
    fun oneMinuteRateAfter(seconds: Int): Long {
        clock.advanceSeconds(seconds)
        return meter.getOneMinuteRate().toLong()
    }

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 5_000
                loopIterationsBeforeThreadSwitch = 5_000
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(SlidingWindowMeterTickOverlapTest::tick, 1) }
                    thread { actor(SlidingWindowMeterTickOverlapTest::tick, 1) }
                }
                post {
                    actor(SlidingWindowMeterTickOverlapTest::mark, 4)
                    actor(SlidingWindowMeterTickOverlapTest::oneMinuteRateAfter, 59)
                }
            }
        }
    }

    private fun warmUp() {
        tick(1)
        mark(1)
        oneMinuteRateAfter(59)
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * Two overlapping ticks after the bucket ring has wrapped (the meter is older than 15 minutes), through
 * Meter.mark() only. 5 events are marked at second 900, then two threads each wait one second and mark
 * 3 and 7 events. All 15 events are at most two seconds old when the one-minute rate is read.
 *
 * Only `classic` was run: from second 900 on cleanOldBuckets() stores a JDK-allocated java.time.Instant into
 * `oldestBucketTime`, a known pitfall of the event-structure checker (sc, jmm were not tried; comment edited after the run).
 */
class SlidingWindowMeterWipedWindowTest {
    private val clock = ManualClock(0)
    private val meter = Meter(SlidingTimeWindowMovingAverages(clock), clock)

    @Operation
    fun markAfter(seconds: Int, n: Int) {
        clock.advanceSeconds(seconds)
        meter.mark(n.toLong())
    }

    @Operation
    fun oneMinuteRate(): Long = meter.getOneMinuteRate().toLong()

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 5_000
                loopIterationsBeforeThreadSwitch = 5_000
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(SlidingWindowMeterWipedWindowTest::markAfter, 900, 5) }
                parallel {
                    thread { actor(SlidingWindowMeterWipedWindowTest::markAfter, 1, 3) }
                    thread { actor(SlidingWindowMeterWipedWindowTest::markAfter, 1, 7) }
                }
                post { actor(SlidingWindowMeterWipedWindowTest::oneMinuteRate) }
            }
        }
    }

    private fun warmUp() {
        markAfter(900, 5)
        markAfter(1, 3)
        oneMinuteRate()
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

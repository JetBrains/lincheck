// resilience4j-core 2.4.0 — the four sliding-window Metrics implementations behind the circuit breaker:
// record() returns the snapshot that includes the recorded call, getSnapshot() the current totals.
import io.github.resilience4j.core.metrics.FixedSizeSlidingWindowMetrics
import io.github.resilience4j.core.metrics.LockFreeFixedSizeSlidingWindowMetrics
import io.github.resilience4j.core.metrics.LockFreeSlidingTimeWindowMetrics
import io.github.resilience4j.core.metrics.Metrics
import io.github.resilience4j.core.metrics.SlidingTimeWindowMetrics
import io.github.resilience4j.core.metrics.Snapshot
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Renders the totals of a snapshot; all five must add up to the calls that are inside the window. */
fun render(s: Snapshot): String =
    "calls=${s.totalNumberOfCalls} failed=${s.numberOfFailedCalls} slow=${s.totalNumberOfSlowCalls} " +
        "slowFailed=${s.numberOfSlowFailedCalls} ms=${s.totalDuration.toMillis()}"

/** 0..3 -> outcome; a `when` instead of `Outcome.values()[i]`, which the event-structure checker cannot run (tool gap). */
fun outcomeOf(i: Int): Metrics.Outcome = when (i) {
    0 -> Metrics.Outcome.SUCCESS
    1 -> Metrics.Outcome.ERROR
    2 -> Metrics.Outcome.SLOW_SUCCESS
    else -> Metrics.Outcome.SLOW_ERROR
}

abstract class MetricsTestBase(private val metrics: Metrics) {
    protected fun doRecord(outcome: Int, millis: Int): String =
        render(metrics.record(millis.toLong(), TimeUnit.MILLISECONDS, outcomeOf(outcome)))

    protected fun doGetSnapshot(): String = render(metrics.getSnapshot())

    protected open fun options(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 2000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** java.time.Clock advanced only by the test; whole seconds, as the time window works on epoch seconds. */
class ManualJavaClock : java.time.Clock() {
    private val seconds = AtomicLong(1_000)
    fun advanceOneSecond() { seconds.incrementAndGet() }
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): java.time.Clock = this
    override fun instant(): Instant = Instant.ofEpochSecond(seconds.get())
}

/** resilience4j Clock advanced only by the test. */
class ManualNanoClock : io.github.resilience4j.core.Clock {
    private val nanos = AtomicLong(0)
    fun advanceOneSecond() { nanos.addAndGet(1_000_000_000L) }
    override fun wallTime(): Long = nanos.get() / 1_000_000L
    override fun monotonicTime(): Long = nanos.get()
}

// Count-based window of the last 2 calls, ReentrantLock.
@Param(name = "outcome", gen = IntGen::class, conf = "0:3")
@Param(name = "millis", gen = IntGen::class, conf = "1:3")
class FixedSizeSlidingWindowMetricsTest : MetricsTestBase(FixedSizeSlidingWindowMetrics(2)) {
    @Operation fun record(@Param(name = "outcome") outcome: Int, @Param(name = "millis") millis: Int) = doRecord(outcome, millis)
    @Operation fun getSnapshot() = doGetSnapshot()
}

// Count-based window of the last 2 calls, lock-free linked list (volatile head/tail/next, CAS).
@Param(name = "outcome", gen = IntGen::class, conf = "0:3")
@Param(name = "millis", gen = IntGen::class, conf = "1:3")
class LockFreeFixedSizeSlidingWindowMetricsTest : MetricsTestBase(LockFreeFixedSizeSlidingWindowMetrics(2)) {
    @Operation fun record(@Param(name = "outcome") outcome: Int, @Param(name = "millis") millis: Int) = doRecord(outcome, millis)
    @Operation fun getSnapshot() = doGetSnapshot()
}

// Time-based window of the last 2 seconds, ReentrantLock.
@Param(name = "outcome", gen = IntGen::class, conf = "0:3")
@Param(name = "millis", gen = IntGen::class, conf = "1:3")
class SlidingTimeWindowMetricsTest private constructor(private val clock: ManualJavaClock) :
    MetricsTestBase(SlidingTimeWindowMetrics(2, clock)) {
    constructor() : this(ManualJavaClock())

    @Operation fun record(@Param(name = "outcome") outcome: Int, @Param(name = "millis") millis: Int) = doRecord(outcome, millis)
    @Operation fun getSnapshot() = doGetSnapshot()
    @Operation fun advanceOneSecond() = clock.advanceOneSecond()
}

// Time-based window of the last 2 seconds, lock-free linked list of immutable time slices.
@Param(name = "outcome", gen = IntGen::class, conf = "0:3")
@Param(name = "millis", gen = IntGen::class, conf = "1:3")
class LockFreeSlidingTimeWindowMetricsTest private constructor(private val clock: ManualNanoClock) :
    MetricsTestBase(LockFreeSlidingTimeWindowMetrics(2, clock)) {
    constructor() : this(ManualNanoClock())

    @Operation fun record(@Param(name = "outcome") outcome: Int, @Param(name = "millis") millis: Int) = doRecord(outcome, millis)
    @Operation fun getSnapshot() = doGetSnapshot()
    @Operation fun advanceOneSecond() = clock.advanceOneSecond()
}

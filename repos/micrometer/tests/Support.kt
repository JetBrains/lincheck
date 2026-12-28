// Shared helpers of the Micrometer tests: a clock the test advances by hand and a registry config without lookups.
import io.micrometer.core.instrument.Clock
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.config.validate.Validated
import io.micrometer.core.instrument.simple.CountingMode
import io.micrometer.core.instrument.simple.SimpleConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

/** A wall clock that only moves when the test calls [advance]; atomic so that a parallel `tick()` is not lost. */
class ManualClock : Clock {
    private val now = AtomicLong(0)
    override fun wallTime(): Long = now.get()
    override fun monotonicTime(): Long = now.get() * 1_000_000
    fun advance(millis: Long) { now.addAndGet(millis) }
}

/**
 * `SimpleConfig.DEFAULT` with the counting mode fixed and no property validation,
 * so that no static config object and no enum lookup run inside the explored code.
 */
class FixedSimpleConfig : SimpleConfig {
    override fun get(key: String): String? = null
    override fun mode(): CountingMode = CountingMode.CUMULATIVE
    override fun validate(): Validated<*> = Validated.none<Any>()
}

/** The count of the counter `c` in [registry], or `null` if the registry has no such meter. */
fun counterIn(registry: MeterRegistry): Double? =
    registry.meters.filterIsInstance<Counter>().singleOrNull { it.id.name == "c" }?.count()

/**
 * Runs once, when a registry test class is loaded and before Lincheck starts: switches java.util.logging off
 * (Micrometer logs through it here, and its warn-once loggers keep static state) and runs the registry code once,
 * so that class initialisers and static loggers are not created inside the explored executions.
 */
object MicrometerWarmUp {
    private val rootLogger: Logger = Logger.getLogger("")

    init {
        rootLogger.level = Level.OFF
        val clock = ManualClock()
        val composite = CompositeMeterRegistry(clock).add(SimpleMeterRegistry(FixedSimpleConfig(), clock))
        composite.counter("c").increment()
        val late = SimpleMeterRegistry(FixedSimpleConfig(), clock)
        composite.add(late)
        check(counterIn(late) == 0.0)
    }

    fun ensure() {}
}

/**
 * Works around a Lincheck crash (NullPointerException in `SnapshotTracker.restoreValues` after the first invocation):
 * the snapshot tracker records the static `IdentityHashMap.NULL_KEY` that `maskNull`/`unmaskNull` read and keeps it
 * as a key of its own `IdentityHashMap`, where it reads back as `null`. The two methods only compare a key with that
 * sentinel, so running them as ignored sections changes nothing in the explored behaviour.
 */
fun LincheckSettings.ignoreIdentityHashMapNullKey(): LincheckSettings = apply {
    modelChecking {
        addGuarantee(forClasses { it == "java.util.IdentityHashMap" }.methods("maskNull", "unmaskNull").ignore())
    }
}

/**
 * The registry code scans `IdentityHashMap` tables of 64 slots (32 iterations per scan) while the other thread spins
 * on the composite's `AtomicBoolean` lock. With the defaults (a thread switch every 10 iterations, a hang after 50)
 * the classic checker preempts every scan and then reports the waiting spin loop as a livelock (L32).
 */
fun LincheckSettings.longFiniteLoops(): LincheckSettings = apply {
    modelChecking {
        loopDetection {
            loopIterationsBeforeThreadSwitch = 100
            loopBound = 500
        }
    }
}

/** Random scenarios of the scout mode: 8 scenarios, 2 threads x 2 operations, 1 before, 1 after. */
fun randomOptions() = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 8
        invocationsPerScenario = 1000
        threads = 2
        operationsPerThread = 2
        operationsBefore = 1
        operationsAfter = 1
    }
}

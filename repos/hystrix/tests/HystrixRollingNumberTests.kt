// Hystrix 1.5.18 (hystrix-core) — com.netflix.hystrix.util.HystrixRollingNumber ("@ThreadSafe").
// The file is in the library's package because the constructor that takes a clock and the Time interface
// are package-private ("package for testing").
package com.netflix.hystrix.util

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/** A clock that never advances: every operation stays in the first bucket. */
private class FixedClock : HystrixRollingNumber.Time {
    override fun getCurrentTimeInMillis(): Long = 0L
}

/** A clock the test advances by one bucket (1 ms) per `tick`. */
private class ManualClock : HystrixRollingNumber.Time {
    val millis = AtomicLong(0L)
    override fun getCurrentTimeInMillis(): Long = millis.get()
}

/**
 * Counters and max-updaters of the current bucket, with the clock kept constant.
 *
 * Only the operations the event-structure checker can execute are used: creating a bucket (a bucket roll)
 * iterates `HystrixRollingNumberEvent.values()` and `getRollingSum` goes through `Arrays.asList`,
 * both of which are known gaps of the checker (see RESULT.md).
 * `slot` is the low bit of the calling thread's Striped64 hash code (see `pinThreadHash`).
 */
@Param(name = "value", gen = IntGen::class, conf = "1:4")
@Param(name = "slot", gen = IntGen::class, conf = "0:1")
class HystrixRollingNumberTest {
    private val number = HystrixRollingNumber(FixedClock(), 10, 10)

    init {
        warmUpStriped64()
        val warmUp = HystrixRollingNumber(FixedClock(), 10, 10)
        warmUp.add(HystrixRollingNumberEvent.SUCCESS, 1L)
        warmUp.updateRollingMax(HystrixRollingNumberEvent.COMMAND_MAX_ACTIVE, 1L)
        warmUp.getValueOfLatestBucket(HystrixRollingNumberEvent.SUCCESS)
        warmUp.getValueOfLatestBucket(HystrixRollingNumberEvent.COMMAND_MAX_ACTIVE)
        // The first (and only) bucket of the instance under test is created here, before the threads start.
        number.getValueOfLatestBucket(HystrixRollingNumberEvent.SUCCESS)
    }

    @Operation
    fun add(@Param(name = "value") value: Int, @Param(name = "slot") slot: Int) {
        pinThreadHash(slot)
        number.add(HystrixRollingNumberEvent.SUCCESS, value.toLong())
    }

    @Operation
    fun sum(): Long = number.getValueOfLatestBucket(HystrixRollingNumberEvent.SUCCESS)

    @Operation
    fun updateMax(@Param(name = "value") value: Int, @Param(name = "slot") slot: Int) {
        pinThreadHash(slot)
        number.updateRollingMax(HystrixRollingNumberEvent.COMMAND_MAX_ACTIVE, value.toLong())
    }

    @Operation
    fun max(): Long = number.getValueOfLatestBucket(HystrixRollingNumberEvent.COMMAND_MAX_ACTIVE)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * An increment that races with a bucket roll. Suspicion (plain interleaving, no relaxed memory needed):
 * thread 2 obtains the current bucket, thread 1 rolls to the next bucket and copies the old bucket into
 * the cumulative sum (HystrixRollingNumber.java:321-323), then thread 2 increments the old bucket —
 * an increment that getCumulativeSum() never reports.
 *
 * The event-structure checker cannot execute a bucket roll (enum `values()`), so only `classic` is expected
 * to give a verdict here.
 */
class RollingNumberCumulativeSumRollTest {
    private val clock = ManualClock()
    private val number = HystrixRollingNumber(clock, 10, 10)

    init {
        // The first bucket, covering [0 ms, 1 ms), is created here, before the threads start.
        number.getValueOfLatestBucket(HystrixRollingNumberEvent.SUCCESS)
    }

    @Operation
    fun increment() {
        Striped64.threadHashCode.remove()
        number.increment(HystrixRollingNumberEvent.SUCCESS)
    }

    @Operation
    fun tick() {
        clock.millis.incrementAndGet()
    }

    @Operation
    fun cumulativeSum(): Long = number.getCumulativeSum(HystrixRollingNumberEvent.SUCCESS)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(RollingNumberCumulativeSumRollTest::tick)
                        actor(RollingNumberCumulativeSumRollTest::increment)
                    }
                    thread { actor(RollingNumberCumulativeSumRollTest::increment) }
                }
                post { actor(RollingNumberCumulativeSumRollTest::cumulativeSum) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * The scenario of [RollingNumberCumulativeSumRollTest] with the classic checker's loop heuristic relaxed.
 *
 * By default a thread is switched out after every 10 iterations of a loop. A bucket roll runs two loops over
 * the 21 values of HystrixRollingNumberEvent before it copies the old bucket into the cumulative sum
 * (Bucket constructor, HystrixRollingNumber.java:383-396), so with the default setting the preempted
 * incrementing thread is always resumed before that copy and the suspected interleaving cannot be scheduled.
 * Only `classic` is meaningful: the event-structure checker cannot execute a bucket roll.
 */
class RollingNumberCumulativeSumRollNoYieldTest {
    private val clock = ManualClock()
    private val number = HystrixRollingNumber(clock, 10, 10)

    init {
        // The first bucket, covering [0 ms, 1 ms), is created here, before the threads start.
        number.getValueOfLatestBucket(HystrixRollingNumberEvent.SUCCESS)
    }

    @Operation
    fun increment() {
        Striped64.threadHashCode.remove()
        number.increment(HystrixRollingNumberEvent.SUCCESS)
    }

    @Operation
    fun tick() {
        clock.millis.incrementAndGet()
    }

    @Operation
    fun rollingSum(): Long = number.getRollingSum(HystrixRollingNumberEvent.SUCCESS)

    @Operation
    fun cumulativeSum(): Long = number.getCumulativeSum(HystrixRollingNumberEvent.SUCCESS)

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopIterationsBeforeThreadSwitch = 40
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(RollingNumberCumulativeSumRollNoYieldTest::tick)
                        actor(RollingNumberCumulativeSumRollNoYieldTest::increment)
                    }
                    thread { actor(RollingNumberCumulativeSumRollNoYieldTest::increment) }
                }
                post {
                    actor(RollingNumberCumulativeSumRollNoYieldTest::rollingSum)
                    actor(RollingNumberCumulativeSumRollNoYieldTest::cumulativeSum)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Not a model-checking test: a single-threaded replay of the suspected interleaving.
 * `increment(type)` is `getCurrentBucket().getAdder(type).increment()` (HystrixRollingNumber.java:99);
 * the replay performs the two halves of thread 2's call separately, through the package-private methods
 * the library itself uses, and runs thread 1's complete operations in between.
 * The test fails when the second increment is missing from getCumulativeSum().
 */
class RollingNumberCumulativeSumReplayTest {
    @Test
    fun replay() {
        val clock = ManualClock()
        val number = HystrixRollingNumber(clock, 10, 10)
        val success = HystrixRollingNumberEvent.SUCCESS
        number.getValueOfLatestBucket(success)                 // the first bucket, [0 ms, 1 ms)

        val bucketSeenByThread2 = number.getCurrentBucket()    // thread 2: first half of increment()
        clock.millis.incrementAndGet()                         // thread 1: tick()
        number.increment(success)                              // thread 1: increment(), rolls to bucket [1 ms, 2 ms)
        bucketSeenByThread2.getAdder(success).increment()      // thread 2: second half of increment()

        val rolling = number.getRollingSum(success)
        val cumulative = number.getCumulativeSum(success)
        println("after two increments: getRollingSum = $rolling, getCumulativeSum = $cumulative")
        check(cumulative == 2L) { "getCumulativeSum() = $cumulative after two completed increments" }
    }
}

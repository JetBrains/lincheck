// greenrobot/EventBus 3.3.1 — minimal witness of the BackgroundPoster race of
// FindingBackgroundPosterConcurrentDeliveryTest: BackgroundPoster submits a second runner to the executor while the
// runner it submitted before has not even started. With the bus's default executor, a cached thread pool
// (EventBusBuilder.java:31), every submitted runner starts at once on its own thread, so two runners means two
// background threads delivering at the same time.
// In a correct poster at most one runner is pending: a runner is submitted only when `executorRunning` is false, the
// same critical section sets it to true, and only a runner that has started sets it back to false.
// The poster is driven directly, as in BackgroundPosterDirectTest; the executor counts the submitted runners that no
// worker has taken yet. BackgroundPosterFixedSecondRunnerTest (in BackgroundPosterFixedTest.kt) runs the same
// scenario against the fixed copy.
package org.greenrobot.eventbus

import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

/** A [ManualExecutor] that also records the largest number of submitted tasks no worker had taken yet. */
class CountingExecutor : AbstractExecutorService() {
    private val slots = AtomicReferenceArray<Runnable?>(8)
    private val pending = AtomicInteger()
    private val maxPending = AtomicInteger()

    override fun execute(command: Runnable) {
        val now = pending.incrementAndGet()
        while (true) {
            val max = maxPending.get()
            if (now <= max || maxPending.compareAndSet(max, now)) break
        }
        for (i in 0 until 8) {
            if (slots.compareAndSet(i, null, command)) return
        }
        throw IllegalStateException("CountingExecutor is full")
    }

    fun runNext(): Boolean {
        for (i in 0 until 8) {
            val task = slots.get(i)
            if (task != null && slots.compareAndSet(i, task, null)) {
                pending.decrementAndGet()
                task.run()
                return true
            }
        }
        return false
    }

    fun maxPending(): Int = maxPending.get()

    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = java.util.ArrayList()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
}

fun countingBus(executor: CountingExecutor): EventBus =
    EventBus.builder()
        .executorService(executor)
        .logger(SilentLogger())
        .logNoSubscriberMessages(false)
        .sendNoSubscriberEvent(false)
        .throwSubscriberException(true)
        .build()

/** BackgroundDeliverySpec plus: never more than one runner waiting to start. */
class SecondRunnerSpec {
    private val posted = StringBuilder()

    fun post(id: Int) {
        if (posted.isNotEmpty()) posted.append(',')
        posted.append(id)
    }

    fun work() {}

    fun drain(): String = "order=$posted maxParallel=1 maxPending=1"
}

class FindingBackgroundPosterSecondRunnerTest {
    private val executor = CountingExecutor()
    private val recorder = BackgroundRecorder()
    private val bus = countingBus(executor)
    private val subscription = Subscription(
        recorder,
        SubscriberMethod(
            BackgroundRecorder::class.java.getMethod("onEvent", NumberEvent::class.java),
            NumberEvent::class.java, ThreadMode.BACKGROUND, 0, false,
        ),
    )
    private val poster = BackgroundPoster(bus)

    /** What EventBus.post does for a BACKGROUND subscriber on the main thread (EventBus.java:457-459). */
    @Operation fun post(id: Int) {
        poster.enqueue(subscription, NumberEvent(id))
    }

    @Operation fun work() {
        executor.runNext()
    }

    @Operation fun drain(): String {
        while (executor.runNext()) {}
        return StringBuilder(recorder.report()).append(" maxPending=").append(executor.maxPending()).toString()
    }

    // Event 1 is queued and its runner submitted before the threads start; thread 1 runs that runner,
    // thread 2 posts events 2 and 3.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            minimizeFailedScenario = false
            sequentialSpecification = SecondRunnerSpec::class.java
            addCustomScenario {
                initial { actor(FindingBackgroundPosterSecondRunnerTest::post, 1) }
                parallel {
                    thread { actor(FindingBackgroundPosterSecondRunnerTest::work) }
                    thread {
                        actor(FindingBackgroundPosterSecondRunnerTest::post, 2)
                        actor(FindingBackgroundPosterSecondRunnerTest::post, 3)
                    }
                }
                post { actor(FindingBackgroundPosterSecondRunnerTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

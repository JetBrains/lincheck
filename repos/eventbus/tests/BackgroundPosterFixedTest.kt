// greenrobot/EventBus 3.3.1 — control for FindingBackgroundPosterConcurrentDeliveryTest: the same scenario against a
// test-only copy of BackgroundPoster in which `executorRunning` is cleared only under the poster's lock.
// EventBus creates its BackgroundPoster itself (EventBus.java:120), so this test drives the copy directly, the way
// EventBus.postToSubscription does for a BACKGROUND subscriber on the main thread (EventBus.java:457-459):
// enqueue(subscription, event) with the bus's own Subscription, PendingPost, PendingPostQueue and invokeSubscriber.
// The package gives access to those package-private classes. No map lookups are involved, so nothing needs to be
// registered inside the run (BackgroundDeliverySpec.register is not used here).
package org.greenrobot.eventbus

import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * BackgroundPoster.java (eventbus-java 3.3.1, lines 25-74) translated to Kotlin with one change: a runner that finds
 * the queue empty clears `executorRunning` in the same critical section and never writes it again; the
 * `finally` write outside the lock (line 70) is kept only for the abnormal exits (interrupt, subscriber exception).
 */
private class BackgroundPosterFixed(private val eventBus: EventBus) : Runnable {
    private val queue = PendingPostQueue()

    @Volatile
    private var executorRunning = false

    fun enqueue(subscription: Subscription, event: Any) {
        val pendingPost = PendingPost.obtainPendingPost(subscription, event)
        synchronized(this) {
            queue.enqueue(pendingPost)
            if (!executorRunning) {
                executorRunning = true
                eventBus.getExecutorService().execute(this)
            }
        }
    }

    override fun run() {
        var stoppedUnderLock = false
        try {
            while (true) {
                var pendingPost: PendingPost? = queue.poll(1000)
                if (pendingPost == null) {
                    pendingPost = pollOrStop()
                    if (pendingPost == null) {
                        stoppedUnderLock = true
                        break
                    }
                }
                eventBus.invokeSubscriber(pendingPost)
            }
        } catch (e: InterruptedException) {
            // as in the original: log and stop
        } finally {
            if (!stoppedUnderLock) stop()
        }
    }

    /** The original's "check again, this time in synchronized" (lines 55-62). */
    private fun pollOrStop(): PendingPost? = synchronized(this) {
        val pendingPost = queue.poll()
        if (pendingPost == null) executorRunning = false
        pendingPost
    }

    private fun stop() = synchronized(this) { executorRunning = false }
}

class BackgroundPosterFixedTest {
    private val executor = ManualExecutor()
    private val recorder = BackgroundRecorder()
    private val bus = quietBus(executor)
    private val subscription = Subscription(
        recorder,
        SubscriberMethod(
            BackgroundRecorder::class.java.getMethod("onEvent", NumberEvent::class.java),
            NumberEvent::class.java, ThreadMode.BACKGROUND, 0, false,
        ),
    )
    private val poster = BackgroundPosterFixed(bus)

    @Operation fun post(id: Int) {
        poster.enqueue(subscription, NumberEvent(id))
    }

    @Operation fun work() {
        executor.runNext()
    }

    @Operation fun drain(): String {
        while (executor.runNext()) {}
        return recorder.report()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            minimizeFailedScenario = false
            sequentialSpecification = BackgroundDeliverySpec::class.java
            addCustomScenario {
                initial { actor(BackgroundPosterFixedTest::post, 1) }
                parallel {
                    thread {
                        actor(BackgroundPosterFixedTest::work)
                        actor(BackgroundPosterFixedTest::work)
                    }
                    thread {
                        actor(BackgroundPosterFixedTest::post, 2)
                        actor(BackgroundPosterFixedTest::post, 3)
                        actor(BackgroundPosterFixedTest::work)
                    }
                }
                post { actor(BackgroundPosterFixedTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * FindingBackgroundPosterSecondRunnerTest's scenario against the fixed copy
 * (added after the runs of BackgroundPosterFixedTest; the code above is unchanged).
 */
class BackgroundPosterFixedSecondRunnerTest {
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
    private val poster = BackgroundPosterFixed(bus)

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

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            minimizeFailedScenario = false
            sequentialSpecification = SecondRunnerSpec::class.java
            addCustomScenario {
                initial { actor(BackgroundPosterFixedSecondRunnerTest::post, 1) }
                parallel {
                    thread { actor(BackgroundPosterFixedSecondRunnerTest::work) }
                    thread {
                        actor(BackgroundPosterFixedSecondRunnerTest::post, 2)
                        actor(BackgroundPosterFixedSecondRunnerTest::post, 3)
                    }
                }
                post { actor(BackgroundPosterFixedSecondRunnerTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

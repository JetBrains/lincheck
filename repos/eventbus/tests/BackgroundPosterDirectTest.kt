// greenrobot/EventBus 3.3.1 — the library's own BackgroundPoster driven exactly like BackgroundPosterFixedTest drives
// the fixed copy (same harness, same scenario, same 2000 invocations), so that the two classic runs compare the
// original and the fix on equal terms. BackgroundPoster is package-private; the package gives access to it.
package org.greenrobot.eventbus

import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BackgroundPosterDirectTest {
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
    private val poster = BackgroundPoster(bus)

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
                initial { actor(BackgroundPosterDirectTest::post, 1) }
                parallel {
                    thread {
                        actor(BackgroundPosterDirectTest::work)
                        actor(BackgroundPosterDirectTest::work)
                    }
                    thread {
                        actor(BackgroundPosterDirectTest::post, 2)
                        actor(BackgroundPosterDirectTest::post, 3)
                        actor(BackgroundPosterDirectTest::work)
                    }
                }
                post { actor(BackgroundPosterDirectTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

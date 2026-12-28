// greenrobot/EventBus 3.3.1 — BackgroundPoster (ThreadMode.BACKGROUND delivery) through the public API.
// Off Android every thread counts as the main thread (EventBus.java:217-225), so post() hands every event of a
// BACKGROUND subscriber to the BackgroundPoster (EventBus.java:457-459), which promises one background thread that
// delivers the events sequentially (ThreadMode.java:49-52).
// Suspicion: BackgroundPoster.run() clears `executorRunning` under the lock when it finds the queue empty and returns,
// and then clears it *again* in its `finally` block, outside the lock (BackgroundPoster.java:55-71). An enqueue that
// starts a new runner in between loses its flag, so the next enqueue starts a second runner while the first is alive.
// The bus runs its tasks on a ManualExecutor: work() runs one submitted task on the calling thread, like a pool worker.
// The subscriber is registered in the initial part, inside the run, because the checker gives Class keys of maps
// filled before the run another hash code (see TestIndex in Support.kt).
import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBackgroundPosterConcurrentDeliveryTest {
    private val executor = ManualExecutor()
    private val recorder = BackgroundRecorder()
    private val bus = quietBus(executor)

    /** Registers the BACKGROUND subscriber; the initial part runs it, inside the run (see TestIndex). */
    @Operation fun register() {
        bus.register(recorder)
    }

    @Operation fun post(id: Int) {
        bus.post(NumberEvent(id))
    }

    @Operation fun work() {
        executor.runNext()
    }

    /** Runs the tasks that are left, then reports the delivery order and the most overlapping handler calls. */
    @Operation fun drain(): String {
        while (executor.runNext()) {}
        return recorder.report()
    }

    // Event 1 is queued before the threads start (one runner submitted). Thread 1 runs that runner and then the next
    // submitted one; thread 2 posts events 2 and 3 and then runs a submitted runner too.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            sequentialSpecification = BackgroundDeliverySpec::class.java
            addCustomScenario {
                initial {
                    actor(FindingBackgroundPosterConcurrentDeliveryTest::register)
                    actor(FindingBackgroundPosterConcurrentDeliveryTest::post, 1)
                }
                parallel {
                    thread {
                        actor(FindingBackgroundPosterConcurrentDeliveryTest::work)
                        actor(FindingBackgroundPosterConcurrentDeliveryTest::work)
                    }
                    thread {
                        actor(FindingBackgroundPosterConcurrentDeliveryTest::post, 2)
                        actor(FindingBackgroundPosterConcurrentDeliveryTest::post, 3)
                        actor(FindingBackgroundPosterConcurrentDeliveryTest::work)
                    }
                }
                post { actor(FindingBackgroundPosterConcurrentDeliveryTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

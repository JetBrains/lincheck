// greenrobot/EventBus 3.3.1 — AsyncPoster (ThreadMode.ASYNC delivery) and its PendingPostQueue, through the public
// API. Every post() of an ASYNC event enqueues one PendingPost and submits the poster once (AsyncPoster.java:34-38);
// every task run polls exactly one PendingPost and throws "No pending post available" if it finds none (lines 41-47).
// The PendingPosts come from the static, synchronized PendingPost pool (PendingPost.java:33-57).
// Checked: post() and work() (one pool worker step) are linearizable against the bus itself run sequentially, no task
// throws, and after all tasks have run every posted event was delivered exactly once.
// ASYNC promises no order ("Subscriber will be called in a separate thread", ThreadMode.java:56-62), so none is checked.
import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicIntegerArray

class AsyncPosterTest {
    private val executor = ManualExecutor()
    private val recorder = AsyncRecorder()
    private val bus = quietBus(executor)
    private val posted = AtomicIntegerArray(4)

    /** Registers the ASYNC subscriber; the initial part runs it, inside the run (see TestIndex in Support.kt). */
    @Operation fun register() {
        bus.register(recorder)
    }

    @Operation fun post(id: Int) {
        posted.incrementAndGet(id)
        bus.post(NumberEvent(id))
    }

    /** One pool worker step: runs one submitted task on this thread; `false` if none was submitted. */
    @Operation fun work(): Boolean = executor.runNext()

    @Validate fun everyEventDeliveredOnce() {
        while (executor.runNext()) {}
        for (id in 0 until 4) {
            check(posted.get(id) == recorder.count(id)) { "an event was not delivered exactly once" }
        }
    }

    // Custom scenarios, because the subscriber must be registered first, inside the run.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 600
            // Two posts race with two workers: a worker may start before the other thread's post has enqueued.
            addCustomScenario {
                initial { actor(AsyncPosterTest::register) }
                parallel {
                    thread { actor(AsyncPosterTest::post, 0); actor(AsyncPosterTest::post, 1) }
                    thread { actor(AsyncPosterTest::work); actor(AsyncPosterTest::work) }
                }
            }
            // A post races with two workers that share the queue with an earlier post.
            addCustomScenario {
                initial { actor(AsyncPosterTest::register); actor(AsyncPosterTest::post, 0) }
                parallel {
                    thread { actor(AsyncPosterTest::post, 1); actor(AsyncPosterTest::work) }
                    thread { actor(AsyncPosterTest::work); actor(AsyncPosterTest::work) }
                }
            }
            // Two workers poll the same queue at once.
            addCustomScenario {
                initial { actor(AsyncPosterTest::register); actor(AsyncPosterTest::post, 0); actor(AsyncPosterTest::post, 1) }
                parallel {
                    thread { actor(AsyncPosterTest::work) }
                    thread { actor(AsyncPosterTest::work); actor(AsyncPosterTest::post, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

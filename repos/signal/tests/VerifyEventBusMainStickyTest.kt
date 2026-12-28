// Verifier's test: F3 (EventBus.subscribeSticky ‖ postSticky) in ThreadMode.MAIN, the only mode the app uses with
// subscribeSticky. Thread 2 plays Android's main thread and subscribes there (as the app's activities, fragments and
// views do); thread 1 posts the newer sticky event from a background thread, so its delivery goes through
// MainThreadPoster and runs when the main looper is next idle, modelled by runMainLooper() in the post part.
// The fake looper lives in VerifyShadowThreadUtil.kt / VerifyShadowSystemClock.kt. Only the classic checker is run.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import org.signal.core.util.ThreadUtil
import org.signal.core.util.eventbus.EventBus
import org.signal.core.util.eventbus.EventHandler
import org.signal.core.util.eventbus.ThreadMode
import java.util.concurrent.CopyOnWriteArrayList

/** An event type used only to create the bus's MainThreadPoster before the scenario. */
class WarmEv

class NoopWarmHandler : EventHandler<WarmEv> {
    override fun onEvent(event: WarmEv) {}
}

class VerifyEventBusMainStickyTest {
    private val bus = EventBus()
    private val seen = CopyOnWriteArrayList<Int>()
    private val handler = RecordingEventHandler(seen)   // declared in EventBusStickyTest.kt
    private val mainQueue = ArrayList<Runnable>()

    init {
        ThreadUtil.mainThread = null
        ThreadUtil.mainQueue = mainQueue
        // A MAIN delivery from a non-main thread creates the bus's `by lazy` MainThreadPoster here, outside the
        // parallel part, and queues its drain runnable (scheduled = true from now on).
        val warm = bus.subscribe(WarmEv::class.java, ThreadMode.MAIN, NoopWarmHandler())
        bus.post(WarmEv())
        warm.unsubscribe()
    }

    @Operation fun postSticky(v: Int) = bus.postSticky(StickyEv(v))

    @Operation fun subscribeStickyOnMain() {
        ThreadUtil.mainThread = Thread.currentThread()
        bus.subscribeSticky(StickyEv::class.java, ThreadMode.MAIN, handler)
    }

    // The main looper runs the queued runnables after the current message (the subscribe call) has returned.
    @Operation fun runMainLooper() {
        while (mainQueue.isNotEmpty()) mainQueue.removeAt(0).run()
    }

    @Operation fun seen(): List<Int> = ArrayList(seen)

    // Sticky event 1 is retained; a background thread posts sticky event 2 while the main thread subscribes.
    // Sequentially the handler sees [1, 2] (subscribed first) or [2] (subscribed second).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            minimizeFailedScenario = false   // the behaviour depends on the calling thread (GUIDE-RUN3 §6)
            addCustomScenario {
                initial { actor(VerifyEventBusMainStickyTest::postSticky, 1) }
                parallel {
                    thread { actor(VerifyEventBusMainStickyTest::postSticky, 2) }
                    thread { actor(VerifyEventBusMainStickyTest::subscribeStickyOnMain) }
                }
                post {
                    actor(VerifyEventBusMainStickyTest::runMainLooper)
                    actor(VerifyEventBusMainStickyTest::seen)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    companion object {
        init {
            val warm = VerifyEventBusMainStickyTest()
            warm.postSticky(1)
            warm.subscribeStickyOnMain()
            warm.postSticky(2)
            warm.runMainLooper()
            check(warm.seen() == listOf(1, 2))
            ThreadUtil.mainThread = null
        }
    }
}

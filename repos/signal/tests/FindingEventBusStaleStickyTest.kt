// Signal-Android @a012ce59 — EventBus.subscribeSticky() can deliver an older sticky event after the newer one:
// the subscriber is added first (EventBus.kt:55) and the sticky events are read afterwards (line 58), while
// postSticky() stores the new event (line 74) and posts it to the subscriptions (line 75) in between.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.eventbus.EventBus
import org.signal.core.util.eventbus.ThreadMode
import java.util.concurrent.CopyOnWriteArrayList

class FindingEventBusStaleStickyTest {
    private val bus = EventBus()
    private val seen = CopyOnWriteArrayList<Int>()
    private val handler = RecordingEventHandler(seen)   // declared in EventBusStickyTest.kt

    @Operation fun postSticky(v: Int) = bus.postSticky(StickyEv(v))
    @Operation fun subscribeSticky() { bus.subscribeSticky(StickyEv::class.java, ThreadMode.POSTING, handler) }
    @Operation fun seen(): List<Int> = ArrayList(seen)

    // Sticky event 1 is retained; one thread posts sticky event 2 while another subscribes.
    // Sequentially the subscriber sees [1, 2] (subscribed first) or [2] (subscribed second): event 2 always last,
    // and no event twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingEventBusStaleStickyTest::postSticky, 1) }
                parallel {
                    thread { actor(FindingEventBusStaleStickyTest::postSticky, 2) }
                    thread { actor(FindingEventBusStaleStickyTest::subscribeSticky) }
                }
                post { actor(FindingEventBusStaleStickyTest::seen) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = FindingEventBusStaleStickyTest()
            warm.postSticky(1)
            warm.subscribeSticky()
            warm.postSticky(2)
            check(warm.seen() == listOf(1, 2))
        }
    }
}

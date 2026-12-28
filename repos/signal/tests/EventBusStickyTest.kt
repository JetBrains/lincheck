// Signal-Android @a012ce59 — core/util org.signal.core.util.eventbus.EventBus (Signal's own replacement of
// greenrobot EventBus): subscriptions in a CopyOnWriteArrayList, sticky events in a ConcurrentHashMap.
// Only ThreadMode.POSTING is tested: ThreadMode.MAIN posts to Android's main looper.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.eventbus.EventBus
import org.signal.core.util.eventbus.EventHandler
import org.signal.core.util.eventbus.ThreadMode
import java.util.concurrent.CopyOnWriteArrayList

/** The event type of the tests: sticky events are kept per class, so all events below replace each other. */
class StickyEv(val v: Int)

/** Records the values of the events delivered to it, in delivery order. */
class RecordingEventHandler(private val seen: MutableList<Int>) : EventHandler<StickyEv> {
    override fun onEvent(event: StickyEv) { seen.add(event.v) }
}

@Param(name = "v", gen = IntGen::class, conf = "1:2")
class EventBusStickyTest {
    private val bus = EventBus()
    private val seen = CopyOnWriteArrayList<Int>()
    private val handler = RecordingEventHandler(seen)

    @Operation fun postSticky(@Param(name = "v") v: Int) = bus.postSticky(StickyEv(v))
    @Operation fun post(@Param(name = "v") v: Int) = bus.post(StickyEv(v))
    @Operation fun subscribeSticky() { bus.subscribeSticky(StickyEv::class.java, ThreadMode.POSTING, handler) }
    @Operation fun removeSticky(): Int? = bus.removeStickyEvent(StickyEv::class.java)?.v
    @Operation fun seen(): List<Int> = ArrayList(seen)

    private fun options() = LincheckSettings {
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

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads EventBus (and its static default instance), its subscription and the collections once,
        // outside the model checker.
        init {
            val warm = EventBusStickyTest()
            warm.postSticky(1)
            warm.subscribeSticky()
            warm.post(2)
            check(warm.seen() == listOf(1, 2) && warm.removeSticky() == 1 && warm.removeSticky() == null)
        }
    }
}

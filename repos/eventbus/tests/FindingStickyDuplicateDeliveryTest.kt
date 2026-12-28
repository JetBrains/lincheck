// greenrobot/EventBus 3.3.1 — sticky events against registration of a sticky subscriber.
// postSticky(e) stores e under synchronized(stickyEvents) and then posts it like any event (EventBus.java:311-317);
// register() of a sticky subscriber adds its subscription and then, in the same synchronized(this) block, delivers the
// stored sticky event to it (lines 151-155, 188-205, 209-215).
// Suspicion 1: postSticky(1) || register(): the event is stored before register looks, and posted after the
// subscription was added, so the subscriber receives it twice ("1,1"); in both sequential orders it receives it once.
// Suspicion 2: two postSticky calls interleave between their store and their post, so the subscriber's last event
// is not the bus's sticky event.
import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStickyDuplicateDeliveryTest {
    private val listener = StickyListener()
    private val bus = quietBus(ManualExecutor())

    @Operation fun postSticky(id: Int) {
        bus.postSticky(StickyEvent(id))
    }

    @Operation fun register() {
        bus.register(listener)
    }

    /** The ids the sticky subscriber received, in order. */
    @Operation fun received(): String = listener.report()

    /** The id of the bus's current sticky event, -1 if none. */
    @Operation fun sticky(): Int {
        val event = bus.getStickyEvent(StickyEvent::class.java) ?: return -1
        return event.id
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingStickyDuplicateDeliveryTest::postSticky, 1) }
                    thread { actor(FindingStickyDuplicateDeliveryTest::register) }
                }
                post { actor(FindingStickyDuplicateDeliveryTest::received) }
            }
            addCustomScenario {
                initial { actor(FindingStickyDuplicateDeliveryTest::register) }
                parallel {
                    thread { actor(FindingStickyDuplicateDeliveryTest::postSticky, 1) }
                    thread { actor(FindingStickyDuplicateDeliveryTest::postSticky, 2) }
                }
                post {
                    actor(FindingStickyDuplicateDeliveryTest::received)
                    actor(FindingStickyDuplicateDeliveryTest::sticky)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

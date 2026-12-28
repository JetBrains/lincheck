// greenrobot/EventBus 3.3.1 — the subscription registry of EventBus and POSTING delivery:
// register / unregister / isRegistered / post / hasSubscriberForEvent on one bus, two subscribers.
// register and unregister change subscriptionsByEventType (a HashMap of CopyOnWriteArrayLists) and typesBySubscriber
// under synchronized(this) (EventBus.java:142-259); post reads the list of the event's type under the same lock and
// iterates it outside the lock (lines 410-435). POSTING handlers run on the posting thread (lines 439-441).
// Event inheritance is switched off here, so every post reads exactly one list;
// FindingRegisterPartialDeliveryTest covers the default (inheritance on).
// Each subscriber has a handler for ChildEvent and one for BaseEvent; post() returns the handlers it reached.
import hunt.eventbus.*
import org.greenrobot.eventbus.EventBusException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "sub", gen = IntGen::class, conf = "0:1")
class EventBusRegistryTest {
    private val a = Listener("a")
    private val b = Listener("b")
    private val bus = quietBus(ManualExecutor(), eventInheritance = false)

    private fun subscriber(i: Int): Listener = if (i == 0) a else b

    @Operation fun register(@Param(name = "sub") i: Int): String =
        try {
            bus.register(subscriber(i))
            "ok"
        } catch (e: EventBusException) {
            "already registered"
        }

    @Operation fun unregister(@Param(name = "sub") i: Int) {
        bus.unregister(subscriber(i))
    }

    @Operation fun isRegistered(@Param(name = "sub") i: Int): Boolean = bus.isRegistered(subscriber(i))

    @Operation fun postChild(): String {
        val event = ChildEvent()
        bus.post(event)
        return event.receiversString()
    }

    @Operation fun postBase(): String {
        val event = BaseEvent()
        bus.post(event)
        return event.receiversString()
    }

    @Operation fun hasSubscriber(): Boolean = bus.hasSubscriberForEvent(ChildEvent::class.java)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

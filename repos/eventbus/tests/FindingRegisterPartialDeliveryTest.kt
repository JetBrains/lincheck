// greenrobot/EventBus 3.3.1 — register / unregister against post with event inheritance on (the default).
// With inheritance, post(event) walks the event's class hierarchy (EventBus.java:389-395) and takes the bus lock once
// per class to read that class's subscription list (lines 410-414). register(subscriber) adds all of a subscriber's
// handlers in one synchronized block (lines 151-155), unregister removes them in one (lines 249-259).
// Suspicion: a post that runs between two of its own list reads sees a subscriber with only some of its handlers.
// The subscriber has a handler for ChildEvent and one for its superclass BaseEvent; post(ChildEvent) returns the
// handlers it reached: "" or "a.child,a.base" in every sequential order.
import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRegisterPartialDeliveryTest {
    private val a = Listener("a")
    private val bus = quietBus(ManualExecutor())

    @Operation fun register() {
        bus.register(a)
    }

    @Operation fun unregister() {
        bus.unregister(a)
    }

    @Operation fun post(): String {
        val event = ChildEvent()
        bus.post(event)
        return event.receiversString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingRegisterPartialDeliveryTest::register) }
                    thread { actor(FindingRegisterPartialDeliveryTest::post) }
                }
            }
            addCustomScenario {
                initial { actor(FindingRegisterPartialDeliveryTest::register) }
                parallel {
                    thread { actor(FindingRegisterPartialDeliveryTest::unregister) }
                    thread { actor(FindingRegisterPartialDeliveryTest::post) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// ktor-events 3.6.1 — io.ktor.events.Events, the only user of ktor-utils' lock-free structures:
// a CopyOnWriteHashMap (one CAS on an atomic reference to an immutable HashMap) from event definition to a
// LockFreeLinkedListHead (io.ktor.util.internal, a copy of the old kotlinx.coroutines list) of handler registrations.
// A new node's links are written with lazySet (release writes, LockFreeLinkedList.kt:320-321) before the CAS that
// publishes it; `raise` and `unsubscribe` traverse the list with `forEach`.
//
// Events promises nothing in writing about threads; it is built from lock-free structures and is the
// application-wide monitor (subscribe / unsubscribe from plugins, raise from request threads), so the specification
// used here is the obvious one: a set of subscriptions, `raise` calls every handler subscribed at that moment in
// subscription order ("Handlers are called in order of subscriptions", Events.kt:42).
// The traversal is not a snapshot, so `raise` runs in parallel with at most one modification.
import io.ktor.events.EventDefinition
import io.ktor.events.Events
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A handler that appends its id to the list passed as the event value. */
class RecordingHandler(private val id: Int) : (MutableList<Int>) -> Unit {
    override fun invoke(calls: MutableList<Int>) {
        calls.add(id)
    }
}

abstract class EventsTestBase {
    private val events = Events()
    private val definition = EventDefinition<MutableList<Int>>()
    private val handlers = arrayOf(RecordingHandler(0), RecordingHandler(1), RecordingHandler(2))

    protected fun doSubscribe(i: Int) {
        events.subscribe(definition, handlers[i])
    }

    protected fun doUnsubscribe(i: Int) {
        events.unsubscribe(definition, handlers[i])
    }

    /** The ids of the handlers that were called, in call order. */
    protected fun doRaise(): List<Int> {
        val calls = ArrayList<Int>()
        events.raise(definition, calls)
        return calls
    }
}

class EventsTest : EventsTestBase() {
    @Operation fun subscribe(i: Int) = doSubscribe(i)
    @Operation fun unsubscribe(i: Int) = doUnsubscribe(i)
    @Operation fun raise(): List<Int> = doRaise()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
        }
    }
        // Two first subscriptions race to create the list of the definition (CopyOnWriteHashMap.computeIfAbsent).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(EventsTest::subscribe, 0) }
                        thread { actor(EventsTest::subscribe, 1) }
                    }
                    post { actor(EventsTest::raise) }
                }
            }
        }
        // A traversal reaches a node whose links were written with lazySet.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(EventsTest::subscribe, 0) }
                    parallel {
                        thread { actor(EventsTest::subscribe, 1) }
                        thread { actor(EventsTest::raise) }
                    }
                    post { actor(EventsTest::raise) }
                }
            }
        }
        // A traversal passes a node that is being removed.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(EventsTest::subscribe, 0); actor(EventsTest::subscribe, 1) }
                    parallel {
                        thread { actor(EventsTest::unsubscribe, 0) }
                        thread { actor(EventsTest::raise) }
                    }
                    post { actor(EventsTest::raise) }
                }
            }
        }
        // The last node is removed while another one is appended behind it.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(EventsTest::subscribe, 0) }
                    parallel {
                        thread { actor(EventsTest::unsubscribe, 0) }
                        thread { actor(EventsTest::subscribe, 1) }
                    }
                    post { actor(EventsTest::raise) }
                }
            }
        }
        // Two adjacent nodes are removed.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(EventsTest::subscribe, 0); actor(EventsTest::subscribe, 1) }
                    parallel {
                        thread { actor(EventsTest::unsubscribe, 0) }
                        thread { actor(EventsTest::unsubscribe, 1) }
                    }
                    post { actor(EventsTest::raise) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Candidate: two threads unsubscribe the same handler; the one that finds the registration already marked as
// removed returns at once (LockFreeLinkedListNode.remove, LockFreeLinkedList.kt:354-357: "was already removed --
// don't try to help"), while the node is still linked, and its own next `raise` calls the handler.
class FindingEventsUnsubscribeTest : EventsTestBase() {
    @Operation fun subscribe(i: Int) = doSubscribe(i)
    @Operation fun unsubscribe(i: Int) = doUnsubscribe(i)
    @Operation fun raise(): List<Int> = doRaise()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingEventsUnsubscribeTest::subscribe, 0) }
                parallel {
                    thread { actor(FindingEventsUnsubscribeTest::unsubscribe, 0) }
                    thread { actor(FindingEventsUnsubscribeTest::unsubscribe, 0); actor(FindingEventsUnsubscribeTest::raise) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

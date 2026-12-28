// greenrobot/EventBus 3.3.1 — verifier's diagnosis of tool gap G3: under the classic checker, the replay that collects
// the trace of FindingStickyDuplicateDeliveryTest's failure ends with other results ("Non-determinism found").
// Hypothesis: the replay starts from other static state than the failing execution. Between the two, Lincheck verifies
// the results by running this test class sequentially, outside the analysis (default sequential specification), and that
// run fills the library's static caches: SubscriberMethodFinder.METHOD_CACHE and FIND_STATE_POOL
// (SubscriberMethodFinder.java:39, 46, 56-72, 95-120) and EventBus.eventTypesCache (EventBus.java:49, 473-488).
// The replay then takes other paths through them (a pooled FindState whose HashMaps are cleared slot by slot instead of
// a new one, a non-empty table instead of an empty one), its switch points fall elsewhere, and the result differs.
// This class is FindingStickyDuplicateDeliveryTest with one change: the same calls run once before the checker starts,
// so the first explored execution already sees the caches in the state that the verification leaves behind.
import hunt.eventbus.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class FindingStickyDuplicateDeliveryWarmTest {
    private val listener = StickyListener()
    private val bus = quietBus(ManualExecutor())

    @Operation fun postSticky(id: Int) {
        bus.postSticky(StickyEvent(id))
    }

    @Operation fun register() {
        bus.register(listener)
    }

    @Operation fun received(): String = listener.report()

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
                    thread { actor(FindingStickyDuplicateDeliveryWarmTest::postSticky, 1) }
                    thread { actor(FindingStickyDuplicateDeliveryWarmTest::register) }
                }
                post { actor(FindingStickyDuplicateDeliveryWarmTest::received) }
            }
            addCustomScenario {
                initial { actor(FindingStickyDuplicateDeliveryWarmTest::register) }
                parallel {
                    thread { actor(FindingStickyDuplicateDeliveryWarmTest::postSticky, 1) }
                    thread { actor(FindingStickyDuplicateDeliveryWarmTest::postSticky, 2) }
                }
                post {
                    actor(FindingStickyDuplicateDeliveryWarmTest::received)
                    actor(FindingStickyDuplicateDeliveryWarmTest::sticky)
                }
            }
        }
    }

    /** The sequential runs of the verification, done once before the checker starts (outside the analysis). */
    private fun warmUp() {
        val a = FindingStickyDuplicateDeliveryWarmTest()
        a.postSticky(1)
        a.register()
        a.received()
        val b = FindingStickyDuplicateDeliveryWarmTest()
        b.register()
        b.postSticky(1)
        b.received()
    }

    @Test fun classic() {
        warmUp()
        Lincheck.runConcurrentTest(options(), this::class.java)
    }
}

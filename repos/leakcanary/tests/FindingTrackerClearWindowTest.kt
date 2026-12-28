// LeakCanary 3.0-alpha-9 — ReferenceQueueRetainedObjectTracker.clearObjectsTrackedBefore clears the matching
// KeyedWeakReferences first (which resets their retained mark) and removes them from the map afterwards
// (ReferenceQueueRetainedObjectTracker.kt:122-127). A thread that asks about a retained object in between sees it
// "not retained" and then "still strongly reachable" (tracked): a state that is neither before nor after the clear.
// Setup: target 0 is watched at uptime 0 and marked retained; one thread clears everything tracked at or before
// uptime 0 while the other asks isRetained, then isStronglyReachable, about target 0.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTrackerClearWindowTest : TrackerFixture() {
    @Operation fun watch(i: Int) = doWatch(i)
    @Operation fun markRetained(i: Int): Boolean = doMarkRetained(i)
    @Operation fun isRetained(i: Int): Boolean? = doIsRetained(i)
    @Operation fun isStronglyReachable(i: Int): Boolean? = doIsStronglyReachable(i)
    @Operation fun clearTrackedBefore(t: Int) = doClearTrackedBefore(t)
    @Operation fun notifications(): Int = doNotifications()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingTrackerClearWindowTest::watch, 0)
                    actor(FindingTrackerClearWindowTest::markRetained, 0)
                }
                parallel {
                    thread { actor(FindingTrackerClearWindowTest::clearTrackedBefore, 0) }
                    thread {
                        actor(FindingTrackerClearWindowTest::isRetained, 0)
                        actor(FindingTrackerClearWindowTest::isStronglyReachable, 0)
                    }
                }
                post { actor(FindingTrackerClearWindowTest::notifications) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

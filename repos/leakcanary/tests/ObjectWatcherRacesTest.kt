// LeakCanary 3.0-alpha-9 — leakcanary.ObjectWatcher, the two races of LeakCanary's own use of it, as custom scenarios
// (the random scenarios of ObjectWatcherTest rarely build any state first). After a heap dump, HeapDumpTrigger calls
// clearObjectsTrackedBefore on AppWatcher.objectWatcher from its background thread (HeapDumpTrigger.kt:196,
// InternalLeakCanary.kt:133), while the main thread runs the delayed retained checks of objects it watched earlier
// (AppWatcher's checkRetainedExecutor posts them to the main handler), and the retained count is read on the
// background thread to decide on the next dump. clearObjectsWatchedBefore is the same clear (ObjectWatcher.kt:99-101).
//
// Scenario 1: one watched object; its retained check races with the clear.
// Scenario 2: one watched, retained object; the clear races with retainedObjectCount, then hasWatchedObjects.
// Determinism as in ObjectWatcherTest: a queuing executor, a manual clock, the watched object held by the test.
import leakcanary.ObjectWatcher
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Suppress("DEPRECATION")
class ObjectWatcherRacesTest {
    private val target = Any()
    private val now = AtomicLong()
    private val pendingChecks = ConcurrentLinkedQueue<Runnable>()
    private val notifications = AtomicInteger()
    private val watcher = ObjectWatcher(
        clock = { now.get() },
        checkRetainedExecutor = Executor { pendingChecks.add(it) }
    ).apply {
        addOnObjectRetainedListener { notifications.incrementAndGet() }
    }

    @Operation fun watch() = watcher.expectWeaklyReachable(target, "test object")
    @Operation fun runCheck(): Boolean {
        val check = pendingChecks.poll() ?: return false
        check.run()
        return true
    }
    @Operation fun retainedObjectCount(): Int = watcher.retainedObjectCount
    @Operation fun hasWatchedObjects(): Boolean = watcher.hasWatchedObjects
    @Operation fun clearObjectsWatchedBefore(t: Int) = watcher.clearObjectsWatchedBefore(t.toLong())
    @Operation fun notifications(): Int = notifications.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(ObjectWatcherRacesTest::watch) }
                parallel {
                    thread { actor(ObjectWatcherRacesTest::clearObjectsWatchedBefore, 0) }
                    thread { actor(ObjectWatcherRacesTest::runCheck) }
                }
                post {
                    actor(ObjectWatcherRacesTest::notifications)
                    actor(ObjectWatcherRacesTest::retainedObjectCount)
                    actor(ObjectWatcherRacesTest::hasWatchedObjects)
                }
            }
            addCustomScenario {
                initial {
                    actor(ObjectWatcherRacesTest::watch)
                    actor(ObjectWatcherRacesTest::runCheck)
                }
                parallel {
                    thread { actor(ObjectWatcherRacesTest::clearObjectsWatchedBefore, 0) }
                    thread {
                        actor(ObjectWatcherRacesTest::retainedObjectCount)
                        actor(ObjectWatcherRacesTest::hasWatchedObjects)
                    }
                }
                post { actor(ObjectWatcherRacesTest::notifications) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Initializes UUID's SecureRandom holder outside the checked executions.
            UUID.randomUUID()
        }
    }
}

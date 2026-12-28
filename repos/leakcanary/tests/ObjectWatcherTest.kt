// LeakCanary 3.0-alpha-9 — leakcanary.ObjectWatcher (deprecated, still the type AppWatcher.objectWatcher exposes),
// documented as "thread safe" (ObjectWatcher.kt:16). It delegates to a ReferenceQueueRetainedObjectTracker
// (ObjectWatcher.kt:26-30): watch() starts tracking and posts the retained check to checkRetainedExecutor
// (lines 87-92); the check marks the object retained and calls the listeners (a CopyOnWriteArraySet).
//
// Determinism: the executor only queues the checks, and the runCheck() operation runs the oldest one; the clock is
// an AtomicLong advanced by tick(); the one watched object is held strongly by the test, so the GC never enqueues
// its weak references. With at most two tracked references (operationsBefore = 2 leaves no room for more set-up),
// the aggregate queries iterate at most two map entries.
import leakcanary.ObjectWatcher
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Suppress("DEPRECATION")
@Param(name = "t", gen = IntGen::class, conf = "0:1")
class ObjectWatcherTest {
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
    @Operation fun hasRetainedObjects(): Boolean = watcher.hasRetainedObjects
    @Operation fun hasWatchedObjects(): Boolean = watcher.hasWatchedObjects
    @Operation fun tick(): Long = now.incrementAndGet()
    @Operation fun clearObjectsWatchedBefore(@Param(name = "t") t: Int) = watcher.clearObjectsWatchedBefore(t.toLong())
    @Operation fun clearWatchedObjects() = watcher.clearWatchedObjects()
    @Operation fun notifications(): Int = notifications.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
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

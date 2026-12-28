// LeakCanary 3.0-alpha-9 — leakcanary.ReferenceQueueRetainedObjectTracker, documented as "thread safe"
// (ReferenceQueueRetainedObjectTracker.kt:16). Tracked objects live in a ConcurrentHashMap<String, KeyedWeakReference>;
// a retained mark is the volatile KeyedWeakReference.retainedUptimeMillis. The clear methods are two steps:
// clear every KeyedWeakReference (which also resets its retained mark), then remove the entries from the map.
//
// Determinism: the tracked objects are held strongly by the test, so the GC never enqueues their weak references;
// the clock is an AtomicLong that only the tick() operation advances; the listener counts its calls.
// Only per-object queries (RetainTrigger.isRetained / isStronglyReachable) are checked: the aggregate counts
// iterate the ConcurrentHashMap and are not promised to be a snapshot.
import leakcanary.ReferenceQueueRetainedObjectTracker
import leakcanary.TriggeredDeletableObjectReporter.RetainTrigger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.time.Duration.Companion.milliseconds

/** One tracker with two target objects, a manual clock and a counting listener; fresh per invocation. */
open class TrackerFixture {
    private val targets = arrayOf(Any(), Any())
    private val now = AtomicLong()
    private val notifications = AtomicInteger()
    private val tracker = ReferenceQueueRetainedObjectTracker({ now.get().milliseconds }) {
        notifications.incrementAndGet()
    }
    // The trigger of the latest watch of each target, shared by the threads (volatile slots).
    private val triggers = AtomicReferenceArray<RetainTrigger?>(2)

    fun doWatch(i: Int) {
        triggers.set(i, tracker.expectDeletionOnTriggerFor(targets[i], "target $i"))
    }

    fun doMarkRetained(i: Int): Boolean {
        val trigger = triggers.get(i) ?: return false
        trigger.markRetainedIfStronglyReachable()
        return true
    }

    fun doIsRetained(i: Int): Boolean? = triggers.get(i)?.isRetained
    fun doIsStronglyReachable(i: Int): Boolean? = triggers.get(i)?.isStronglyReachable
    fun doTick(): Long = now.incrementAndGet()
    fun doClearTrackedBefore(t: Int) = tracker.clearObjectsTrackedBefore(t.milliseconds)
    fun doClearAll() = tracker.clearAllObjectsTracked()
    fun doNotifications(): Int = notifications.get()

    companion object {
        init {
            // Initializes UUID's SecureRandom holder outside the checked executions.
            UUID.randomUUID()
        }
    }
}

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class RetainedObjectTrackerTest : TrackerFixture() {
    @Operation fun watch(@Param(name = "i") i: Int) = doWatch(i)
    @Operation fun markRetained(@Param(name = "i") i: Int): Boolean = doMarkRetained(i)
    @Operation fun isRetained(@Param(name = "i") i: Int): Boolean? = doIsRetained(i)
    @Operation fun isStronglyReachable(@Param(name = "i") i: Int): Boolean? = doIsStronglyReachable(i)
    @Operation fun tick(): Long = doTick()
    @Operation fun clearTrackedBefore(@Param(name = "i") t: Int) = doClearTrackedBefore(t)
    @Operation fun clearAll() = doClearAll()
    @Operation fun notifications(): Int = doNotifications()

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
}

// Verifier's control for F1: the scenario of FindingTrackerClearWindowTest against a test-only copy of
// leakcanary.ReferenceQueueRetainedObjectTracker (3.0-alpha-9) whose two clears remove each entry from the map
// before clearing its KeyedWeakReference. Everything else is the original code. Expected: classic PASS, which shows
// that the scenario's expectation is met by a tracker whose clears are atomic per entry.
import leakcanary.KeyedWeakReference
import leakcanary.OnObjectRetainedListener
import leakcanary.RetainedObjectTracker
import leakcanary.TriggeredDeletableObjectReporter
import leakcanary.TriggeredDeletableObjectReporter.RetainTrigger
import leakcanary.UptimeClock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.ref.ReferenceQueue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class ReferenceQueueRetainedObjectTrackerFixed(
  private val clock: UptimeClock,
  private val onObjectRetainedListener: OnObjectRetainedListener
) : RetainedObjectTracker, TriggeredDeletableObjectReporter {
  private val watchedObjects: MutableMap<String, KeyedWeakReference> = ConcurrentHashMap()
  private val queue = ReferenceQueue<Any>()

  override val hasRetainedObjects: Boolean
    get() {
      removeWeaklyReachableObjects()
      return watchedObjects.any { it.value.retained }
    }

  override val retainedObjectCount: Int
    get() {
      removeWeaklyReachableObjects()
      return watchedObjects.count { it.value.retained }
    }

  override val hasTrackedObjects: Boolean
    get() {
      removeWeaklyReachableObjects()
      return watchedObjects.isNotEmpty()
    }

  override val trackedObjectCount: Int
    get() {
      removeWeaklyReachableObjects()
      return watchedObjects.size
    }

  override fun expectDeletionOnTriggerFor(target: Any, reason: String): RetainTrigger {
    removeWeaklyReachableObjects()
    val key = UUID.randomUUID().toString()
    val watchUptime = clock.uptime()
    val reference = KeyedWeakReference(target, key, reason, watchUptime.inWholeMilliseconds, queue)
    watchedObjects[key] = reference
    return object : RetainTrigger {
      override val isStronglyReachable: Boolean
        get() {
          removeWeaklyReachableObjects()
          val weakRef = watchedObjects[key]
          return weakRef != null
        }

      override val isRetained: Boolean
        get() {
          removeWeaklyReachableObjects()
          val weakRef = watchedObjects[key]
          return weakRef?.retained ?: false
        }

      override fun markRetainedIfStronglyReachable() {
        moveToRetained(key)
      }
    }
  }

  // Changed: remove first, then clear (the original clears all matching references, then removes their keys).
  override fun clearObjectsTrackedBefore(uptime: Duration) {
    val weakRefsToRemove =
      watchedObjects.filter { it.value.watchUptimeMillis <= uptime.inWholeMilliseconds }
    weakRefsToRemove.keys.forEach { watchedObjects.remove(it)?.clear() }
  }

  // Changed in the same way.
  override fun clearAllObjectsTracked() {
    watchedObjects.keys.forEach { watchedObjects.remove(it)?.clear() }
  }

  private fun moveToRetained(key: String) {
    removeWeaklyReachableObjects()
    val retainedRef = watchedObjects[key]
    if (retainedRef != null) {
      retainedRef.retainedUptimeMillis = clock.uptime().inWholeMilliseconds
      onObjectRetainedListener.onObjectRetained()
    }
  }

  private fun removeWeaklyReachableObjects() {
    var ref: KeyedWeakReference?
    do {
      ref = queue.poll() as KeyedWeakReference?
      if (ref != null) {
        watchedObjects.remove(ref.key)
      }
    } while (ref != null)
  }
}

class FindingTrackerClearWindowFixedTest {
    private val target = Any()
    private val now = AtomicLong()
    private val notifications = AtomicInteger()
    private val tracker = ReferenceQueueRetainedObjectTrackerFixed({ now.get().milliseconds }) {
        notifications.incrementAndGet()
    }
    private val trigger = AtomicReference<RetainTrigger?>()

    @Operation fun watch(i: Int) = trigger.set(tracker.expectDeletionOnTriggerFor(target, "target $i"))
    @Operation fun markRetained(i: Int): Boolean {
        val t = trigger.get() ?: return false
        t.markRetainedIfStronglyReachable()
        return true
    }
    @Operation fun isRetained(i: Int): Boolean? = trigger.get()?.isRetained
    @Operation fun isStronglyReachable(i: Int): Boolean? = trigger.get()?.isStronglyReachable
    @Operation fun clearTrackedBefore(t: Int) = tracker.clearObjectsTrackedBefore(t.milliseconds)
    @Operation fun notifications(): Int = notifications.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingTrackerClearWindowFixedTest::watch, 0)
                    actor(FindingTrackerClearWindowFixedTest::markRetained, 0)
                }
                parallel {
                    thread { actor(FindingTrackerClearWindowFixedTest::clearTrackedBefore, 0) }
                    thread {
                        actor(FindingTrackerClearWindowFixedTest::isRetained, 0)
                        actor(FindingTrackerClearWindowFixedTest::isStronglyReachable, 0)
                    }
                }
                post { actor(FindingTrackerClearWindowFixedTest::notifications) }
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

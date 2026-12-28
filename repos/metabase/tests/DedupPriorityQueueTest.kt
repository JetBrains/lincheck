// metabase/metabase @94ab3cde — the notification queue of metabase.notification.send: `DedupPriorityQueue`
// (src/metabase/notification/send.clj:375-455), a java.util.PriorityQueue of entries ordered by deadline plus a
// ConcurrentHashMap from queue key to the latest notification, both guarded by one ReentrantLock with a Condition.
//
// Contract (create-dedup-priority-queue, lines 443-449): "A thread-safe, prioritized notification queue with the
// following properties: Notifications are identified by their queue key [...] Prioritized by deadline; Adding a
// notification with a queue key already in the queue replaces the existing one; Taking from an empty queue blocks
// until a notification is available; Multiple threads can safely add and take from the queue concurrently".
// put-notification!: "If a notification with the same queue key is already in the queue, replace it and return the
// replaced one." (line 392).
//
// java-time's clock is fixed (MetabaseSupport.kt), so every deadline is the same and the queue order does not
// depend on when an operation runs. Takes use a timeout of 0: return null at once when the queue is empty.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "id", gen = IntGen::class, conf = "2:3")
@Param(name = "version", gen = IntGen::class, conf = "1:3")
class DedupPriorityQueueTest {
    companion object { init { Metabase.touch() } }

    private val queue = Metabase.newNotificationQueue()

    /** Returns the `:version` of the notification it replaced, or null. */
    @Operation fun put(@Param(name = "id") id: Int, @Param(name = "version") version: Int): Long? =
        Metabase.put(queue, id, version)

    /** The notification taken, as "id/version", or null. */
    @Operation fun take(): String? = Metabase.take(queue)

    @Operation fun size(): Int = Metabase.size(queue)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A replacement races with a take of the same queue key.
            addCustomScenario {
                initial { actor(DedupPriorityQueueTest::put, 2, 1) }
                parallel {
                    thread { actor(DedupPriorityQueueTest::put, 2, 2); actor(DedupPriorityQueueTest::put, 3, 1) }
                    thread { actor(DedupPriorityQueueTest::take); actor(DedupPriorityQueueTest::take) }
                }
                post { actor(DedupPriorityQueueTest::size); actor(DedupPriorityQueueTest::take) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

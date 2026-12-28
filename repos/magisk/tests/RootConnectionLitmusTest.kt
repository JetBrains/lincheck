// Magisk @5ac1a111 (an app, not published) — com.topjohnwu.magisk.core.utils.RootUtils.Connection
// (app/core/src/main/java/com/topjohnwu/magisk/core/utils/RootUtils.kt:92-134): a latch built on
// AbstractQueuedSynchronizer (tryReleaseShared is CountDownLatch.Sync's, with a count of 1) that the app resets when
// the root service dies. onServiceConnected() stores the service proxy and its remote FileSystemManager in the plain
// companion fields `obj` and `fs` (lines 99-102) and then releases the latch (line 103); onServiceDisconnected()
// sets the count back to 1 and clears `obj` (lines 107-108). Worker threads call await() (lines 126-134), and the
// companion getters of `fs` and `obj` await before they read the field (lines 137-148).
//
// Litmus: the root service was connected and has died; the binder thread delivers the new connection while a worker
// awaits it and then asks the service for a process and reads the file system. The worker must use the NEW service
// and the NEW file system: "proc=2 fs=2". A missing happens-before edge shows up as proc=null (the null that
// onServiceDisconnected stored) or fs=1 (the file system of the dead service).
//
// Connection is a Kotlin object; every execution uses a fresh instance (Unsafe.allocateInstance: AQS state 0, empty
// queue) so that no AQS queue node survives from one execution to the next. The companion getters still call
// await() on the singleton, which the warm-up below leaves released, so they never block; the worker's await() on
// the fresh instance is the synchronisation under test.
import android.app.ActivityManager
import android.content.ComponentName
import android.os.Binder
import android.os.IBinder
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.utils.IRootUtils
import com.topjohnwu.magisk.core.utils.RootUtils
import com.topjohnwu.superuser.nio.FileSystemManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import sun.misc.Unsafe
import kotlin.concurrent.thread

/** A binder that carries the id of the root service instance it belongs to. */
class IdBinder(@JvmField val id: Int) : Binder()

/** A root service instance: it answers every process query with its own [id] as the pid. */
class FakeRootService(private val id: Int) : IRootUtils.Stub() {
    private val fsBinder = IdBinder(id)
    override fun getAppProcess(pid: Int): ActivityManager.RunningAppProcessInfo =
        ActivityManager.RunningAppProcessInfo().also { it.pid = id }
    override fun getFileSystem(): IBinder = fsBinder
    override fun addSystemlessHosts(): Boolean = true
}

private val UNSAFE: Unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let {
    it.isAccessible = true
    it.get(null) as Unsafe
}

private const val EXPECTED = "proc=2 fs=2"

/** Returns what the worker saw: the pid the service answered and the id of the file system's binder. */
fun reconnectScenario(): String {
    val name = ComponentName("com.topjohnwu.magisk", "com.topjohnwu.magisk.core.utils.RootUtils")
    val conn = UNSAFE.allocateInstance(RootUtils.Connection::class.java) as RootUtils.Connection
    conn.onServiceConnected(name, FakeRootService(1))  // the root service is bound ...
    conn.onServiceDisconnected(name)                     // ... and dies: count 1, obj = null, rebind requested
    var seen = "worker did not finish"
    val binderThread = thread { conn.onServiceConnected(name, FakeRootService(2)) }
    val worker = thread {
        conn.await()
        val pid = RootUtils.getAppProcess(42)?.pid
        val fs = RootUtils.fs
        val fsId = ((fs as? FileSystemManager.Remote)?.binder as? IdBinder)?.id
        seen = "proc=$pid fs=$fsId"
    }
    binderThread.join()
    worker.join()
    return seen
}

class RootConnectionLitmusTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(EXPECTED)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 5000) { reconnectScenario() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 5000) { reconnectScenario() })

    @Test fun classic() = Lincheck.runConcurrentTest(3000) {
        val seen = reconnectScenario()
        check(seen == EXPECTED) { "outcome $seen" }
    }

    companion object {
        init {
            // The app has a root shell; the singleton latch is released once, as after the first connection,
            // so the companion getters' own await() never blocks. Loads every class outside the checker.
            Info.isRooted = true
            RootUtils.Connection.onServiceConnected(
                ComponentName("com.topjohnwu.magisk", "warm-up"), FakeRootService(0)
            )
            check(reconnectScenario() == EXPECTED)
        }
    }
}

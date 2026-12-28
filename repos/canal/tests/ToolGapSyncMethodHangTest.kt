// Verifier's reduction of the agent's G2 after the warm-up check (ToolGapClinitWarmupServerTest): with the JDK's
// locale providers initialised before the run, FindingServerAckRollbackTest.classic still hangs, now with the
// rollback thread suspended at MemoryMetaManager.java:149 (Collections.min over a ConcurrentHashMap) inside the
// synchronized MemoryClientIdentityBatch.removePositionRange, and the ack thread at the entry of the same method.
// So the class initialiser was incidental. Three programs of the same shape, smallest first; in each, two threads call
// a synchronized method that walks a ConcurrentHashMap, on one object created inside the run:
//   plainObject       — SyncMin, removePositionRange's shape (containsKey, Collections.min of the keys, remove);
//   guavaComputingMap — the same SyncMin, created by canal's MigrateMap.makeComputingMap, as MemoryMetaManager
//                       creates its MemoryClientIdentityBatch (MemoryMetaManager.java:22);
//   memoryMetaManager — canal's MemoryMetaManager itself: two batches, removeBatch(1) || removeBatch(2).
// None of them can block for long in the JVM. Each runs 200 classic invocations with a 20 s invocation timeout.
import com.alibaba.otter.canal.meta.MemoryMetaManager
import com.alibaba.otter.canal.protocol.ClientIdentity
import com.alibaba.otter.canal.protocol.position.LogPosition
import com.alibaba.otter.canal.protocol.position.PositionRange
import com.google.common.collect.MigrateMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** The shape of MemoryClientIdentityBatch.removePositionRange (MemoryMetaManager.java:147-160). */
class SyncMin {
    private val map = ConcurrentHashMap<Long, String>()

    init {
        map[2L] = "a"
        map[3L] = "b"
    }

    @Synchronized fun remove(id: Long): String {
        if (!map.containsKey(id)) return "absent"
        val min = Collections.min(map.keys)
        if (min != id) return "notFirst"
        map.remove(id)
        return "ok"
    }
}

class SyncMinRemover(private val o: SyncMin, private val id: Long, private val out: Array<String?>, private val i: Int) : Runnable {
    override fun run() { out[i] = o.remove(id) }
}

fun syncMinProgram(o: SyncMin): String {
    val out = arrayOfNulls<String>(2)
    val t1 = Thread(SyncMinRemover(o, 2L, out, 0))
    val t2 = Thread(SyncMinRemover(o, 3L, out, 1))
    t1.start(); t2.start()
    t1.join(); t2.join()
    return "" + out[0] + "/" + out[1]
}

fun guavaSyncMinProgram(): String {
    val m = MigrateMap.makeComputingMap<String, SyncMin>(com.google.common.base.Function<String, SyncMin> { SyncMin() })
    return syncMinProgram(m.get("k")!!)
}

class MetaRemover(
    private val m: MemoryMetaManager, private val c: ClientIdentity, private val id: Long,
    private val out: Array<String?>, private val i: Int,
) : Runnable {
    override fun run() {
        out[i] = try {
            if (m.removeBatch(c, id) != null) "ok" else "null"
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }
    }
}

fun metaProgram(): String {
    val m = MemoryMetaManager()
    m.start()
    val c = ClientIdentity("example", 1001.toShort())
    m.addBatch(c, PositionRange<LogPosition>())
    m.addBatch(c, PositionRange<LogPosition>())
    val out = arrayOfNulls<String>(2)
    val t1 = Thread(MetaRemover(m, c, 1L, out, 0))
    val t2 = Thread(MetaRemover(m, c, 2L, out, 1))
    t1.start(); t2.start()
    t1.join(); t2.join()
    return "" + out[0] + "/" + out[1]
}

class ToolGapSyncMethodHangTest {
    private fun settings() = LincheckSettings {
        invocationTimeoutMs = 20_000
        modelChecking()
    }

    private fun verdict(name: String, e: Throwable?): String {
        if (e == null) return "$name=pass"
        val text = e.toString()
        println("== $name failed:\n$text")
        return "$name=" + (if (text.contains("has hung")) "HUNG" else "FAIL")
    }

    @Test fun classic() {
        check(String.format("%d", 1) == "1") // locale providers initialised outside the runs
        val results = mutableListOf<String>()
        results += verdict("plainObject", runCatching {
            Lincheck.runConcurrentTest(200, settings()) { check(syncMinProgram(SyncMin()) in setOf("ok/ok", "ok/notFirst")) }
        }.exceptionOrNull())
        results += verdict("guavaComputingMap", runCatching {
            Lincheck.runConcurrentTest(200, settings()) { check(guavaSyncMinProgram() in setOf("ok/ok", "ok/notFirst")) }
        }.exceptionOrNull())
        results += verdict("memoryMetaManager", runCatching {
            Lincheck.runConcurrentTest(200, settings()) {
                check(metaProgram() in setOf("ok/ok", "ok/CanalMetaManagerException"))
            }
        }.exceptionOrNull())
        println("HUNT_SUMMARY " + results.joinToString(" "))
        check(results.all { it.endsWith("=pass") }) { results.joinToString(" ") }
    }
}

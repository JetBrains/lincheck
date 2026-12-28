// nacos-client 3.3.1 — CacheData (the client's per-config listener state).
// CacheData.java:162-166 says content, md5 and encryptedDataKey "must be updated and read under this lock
// [configLock] to prevent mixed-version reads (e.g., content A with md5/key from version B)".
// checkListenerMd5() (lines 441-446) reads them without the lock: it compares md5, then reads content and reads md5
// again for the notification. A concurrent setConfigContentAndKey() between the two reads makes the listener receive
// the old content while it is marked as having received the new md5, so no later check notifies it again.
// ClientWorker runs that update concurrently: refreshContentAndCheck() (config task thread, no cache lock) stores a
// version and calls checkListenerMd5(); addTenantListenersWithContent() (user thread, lock of the CacheData object
// only) stores another one.
package com.alibaba.nacos.client.config.impl

import com.alibaba.nacos.api.config.listener.Listener
import com.alibaba.nacos.client.config.filter.impl.ConfigFilterChainManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Properties
import java.util.concurrent.Delayed
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** An application config listener without an executor (notified on the calling thread); remembers the last content. */
class RecordingConfigListener : Listener {
    var last: String = "none"

    override fun getExecutor(): Executor? = null

    override fun receiveConfigInfo(configInfo: String?) {
        last = configInfo ?: "null"
    }
}

/**
 * Stands in for CacheData's static "notify block monitor": every notification schedules a 60-second warning on it
 * and cancels it at the end. The fake never starts a thread; the warning is a log line and does not affect the state.
 */
class NoopScheduler : ScheduledThreadPoolExecutor(1) {
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> = NoopFuture
}

object NoopFuture : ScheduledFuture<Any?> {
    override fun getDelay(unit: TimeUnit): Long = 0
    override fun compareTo(other: Delayed?): Int = 0
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
    override fun isCancelled(): Boolean = false
    override fun isDone(): Boolean = true
    override fun get(): Any? = null
    override fun get(timeout: Long, unit: TimeUnit): Any? = null
}

class FindingCacheDataMixedVersionTest {
    private val listener = RecordingConfigListener()
    private val cache = CacheData(FILTERS, "hunt", "data", "group", "tenant").also {
        it.setConfigContentAndKey(null, null) // the config does not exist yet: md5 = "" (Constants.NULL)
        it.addListener(listener)              // the listener is registered with lastCallMd5 = ""
    }

    /** The config task thread stores the version it fetched (refreshContentAndCheck, ClientWorker.java:1214). */
    @Operation fun store(content: String) = cache.setConfigContentAndKey(content, null)

    /** ... and then notifies the listeners whose md5 differs (ClientWorker.java:1226). */
    @Operation fun checkListenerMd5() = cache.checkListenerMd5()

    /** Another thread stores a newer version: the config was deleted on the server (content null, md5 ""). */
    @Operation fun delete() = cache.setConfigContentAndKey(null, null)

    /** A later listen round (executeConfigListen, ClientWorker.java:1086): check again, then report the state. */
    @Operation fun checkAndReport(): String {
        cache.checkListenerMd5()
        return "listener=" + listener.last + " cache=" + (cache.content ?: "null")
    }

    // Sequentially the report is "listener=null cache=null" (the check notified "A", the next check the deletion) or
    // "listener=none cache=null" (the deletion came first, the listener was never notified).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCacheDataMixedVersionTest::store, "A") }
                parallel {
                    thread { actor(FindingCacheDataMixedVersionTest::checkListenerMd5) }
                    thread { actor(FindingCacheDataMixedVersionTest::delete) }
                }
                post { actor(FindingCacheDataMixedVersionTest::checkAndReport) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        /** No config filters: the only registered one (encryption) acts on "cipher-" data ids only. */
        val FILTERS: ConfigFilterChainManager = ConfigFilterChainManager(Properties()).also {
            val f = ConfigFilterChainManager::class.java.getDeclaredField("filters")
            f.isAccessible = true
            (f.get(it) as MutableList<*>).clear()
        }

        // Outside the model checker: no snapshot files are read from disk, the fake monitor replaces the static
        // thread pool, and one full round loads and initialises every class (MD5, logging, the listener's name).
        init {
            CacheData.initSnapshot = false
            CacheData.scheduledExecutor = NoopScheduler()
            val l = RecordingConfigListener()
            val c = CacheData(FILTERS, "hunt", "data", "group", "tenant")
            c.setConfigContentAndKey(null, null)
            c.addListener(l)
            c.setConfigContentAndKey("A", null)
            c.checkListenerMd5()
            check(l.last == "A")
            c.setConfigContentAndKey(null, null)
            c.checkListenerMd5()
            check(l.last == "null")
            check(RecordingConfigListener::class.java.simpleName.isNotEmpty())
        }
    }
}

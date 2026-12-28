// Verifier's test (run 3). Magisk @5ac1a111 — IntDBProperty (DBConfig.kt:25-47), used as the app uses it:
// ONE thread (the main thread) changes a setting twice, and the launched database writes run on a pool, as
// GlobalScope.launch runs them on Dispatchers.Default (Config.kt:16). The pool is test-controlled: dispatch() queues
// the coroutine in FIFO order, and two worker threads each take one queued coroutine and run it, the way two idle
// Default workers can each pick up one task. Nothing else is changed: the same SettingsDao fake as the agent's tests.
// Sequentially the writes run in FIFO order, so the table always ends with the last value set (3).
import com.topjohnwu.magisk.core.data.magiskdb.SettingsDao
import com.topjohnwu.magisk.core.repository.DBConfig
import com.topjohnwu.magisk.core.repository.IntDBProperty
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

/** A pool dispatcher: dispatch() queues the block; [runOne] is one worker taking the oldest block and running it. */
class QueuePoolDispatcher : CoroutineDispatcher() {
    private val queue = ConcurrentLinkedQueue<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
    fun runOne(): Boolean {
        val block = queue.poll() ?: return false
        block.run()
        return true
    }
    fun drain() { while (runOne()) Unit }
}

class PoolDbConfig(override val settingsDB: SettingsDao, pool: QueuePoolDispatcher) : DBConfig {
    override val coroutineScope: CoroutineScope = object : CoroutineScope {
        override val coroutineContext: CoroutineContext = pool
    }
    val zygiskProperty: IntDBProperty = dbSettings(KEY, 0)
    var zygisk by zygiskProperty

    companion object {
        const val KEY = "zygisk"
    }
}

class VerifyDBPropertyMainThreadTest {
    private val db = SettingsDao()
    private val pool = QueuePoolDispatcher()
    private val config = PoolDbConfig(db, pool)

    /** `Config.zygisk = v`, on the main thread. */
    @Operation fun set(v: Int) { config.zygisk = v }

    /** One pool worker: runs the oldest launched database write, if any. */
    @Operation fun worker(): Boolean = pool.runOne()

    /** Runs the writes still queued (in FIFO order). */
    @Operation fun drain() = pool.drain()

    @Operation fun get(): Int = config.zygisk

    @Operation fun stored(): Int = db.stored(PoolDbConfig.KEY, 0)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread {
                        actor(VerifyDBPropertyMainThreadTest::set, 2)
                        actor(VerifyDBPropertyMainThreadTest::set, 3)
                    }
                    thread { actor(VerifyDBPropertyMainThreadTest::worker) }
                    thread { actor(VerifyDBPropertyMainThreadTest::worker) }
                }
                post {
                    actor(VerifyDBPropertyMainThreadTest::drain)
                    actor(VerifyDBPropertyMainThreadTest::get)
                    actor(VerifyDBPropertyMainThreadTest::stored)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

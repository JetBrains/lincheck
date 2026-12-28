// Shared helpers of the Magisk tests (topjohnwu/Magisk @5ac1a11142c4211d371b08edf2a60d67650d0adc).
import com.topjohnwu.magisk.core.data.magiskdb.SettingsDao
import com.topjohnwu.magisk.core.repository.DBConfig
import com.topjohnwu.magisk.core.repository.IntDBProperty
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.CoroutineContext

/** Runs every dispatched coroutine at once in the dispatching thread, as a direct executor does. */
class DirectDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
}

/**
 * A [DBConfig] declared like Magisk's `Config` (Config.kt:11-16, 115-119): one Int setting `by dbSettings(..)`, named
 * after `zygisk` (a BoolDBProperty over the same IntDBProperty). `Config.coroutineScope` is `GlobalScope` (no `Job`,
 * coroutines on `Dispatchers.Default`); this scope has no `Job` either, and runs them in the calling thread.
 */
class TestDbConfig(override val settingsDB: SettingsDao) : DBConfig {
    override val coroutineScope: CoroutineScope = object : CoroutineScope {
        override val coroutineContext: CoroutineContext = DirectDispatcher()
    }
    val zygiskProperty: IntDBProperty = dbSettings(KEY, 0)
    var zygisk by zygiskProperty

    companion object {
        const val KEY = "zygisk"
    }
}

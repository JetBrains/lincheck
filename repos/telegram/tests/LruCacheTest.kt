// Telegram-Android @4a0740dc — org.telegram.messenger.LruCache (TMessagesProj/src/main/java/org/telegram/messenger/
// LruCache.java): ImageLoader's memory caches (memCache, smallImagesMemCache, wallpaperMemCache, lottieMemCache).
// Javadoc (lines 18-24): "Static library version of android.util.LruCache ... See the framework SDK documentation
// for a class overview", which says "This class is thread-safe." get/put/remove/trimToSize hold the cache's monitor
// for the main map; Telegram's additions do not: moveToFront (lines 76-81), contains (lines 196-198), getFilterKeys
// (lines 68-74) and the filter-key bookkeeping in put/remove (lines 103-113, 178-188). ImageLoader writes the cache
// on the UI thread; NotificationsController reads it on its own queue (getImageFromMemory, line 4701 there),
// while the UI thread moves entries to the front.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "k", gen = IntGen::class, conf = "0:3")
class LruCacheTest {
    private val f = LruCacheFixture(2)

    @Operation fun put(@Param(name = "k") k: Int, v: Int): String? = f.cache.put(LruCacheFixture.KEYS[k], "v$v")
    @Operation fun get(@Param(name = "k") k: Int): String? = f.cache.get(LruCacheFixture.KEYS[k])
    @Operation fun remove(@Param(name = "k") k: Int): String? = f.cache.remove(LruCacheFixture.KEYS[k])
    @Operation fun moveToFront(@Param(name = "k") k: Int) = f.cache.moveToFront(LruCacheFixture.KEYS[k])
    @Operation fun filters(): String = f.filters("a")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

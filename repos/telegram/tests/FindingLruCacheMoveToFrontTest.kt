// Telegram-Android @4a0740dc — org.telegram.messenger.LruCache: moveToFront(key) removes the entry and puts it back
// (lines 76-81) without the cache's monitor. A get(key) on another thread, which holds the monitor (lines 59-64),
// can run between the two steps and miss an entry that is in the cache all the time. ImageLoader.moveToFront runs on
// the UI thread (ImageReceiver.java:3231-3247); NotificationsController reads the same cache on its own queue
// (getImageFromMemory, NotificationsController.java:4701).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLruCacheMoveToFrontTest {
    private val f = LruCacheFixture(2)

    @Operation fun put(k: Int): String? = f.cache.put(LruCacheFixture.KEYS[k], "v")
    @Operation fun get(k: Int): String? = f.cache.get(LruCacheFixture.KEYS[k])
    @Operation fun moveToFront(k: Int) = f.cache.moveToFront(LruCacheFixture.KEYS[k])

    // Image "a" is cached; the UI thread moves it to the front while another thread looks it up.
    // In any order get("a") returns "v".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingLruCacheMoveToFrontTest::put, 0) }
                parallel {
                    thread { actor(FindingLruCacheMoveToFrontTest::moveToFront, 0) }
                    thread { actor(FindingLruCacheMoveToFrontTest::get, 0) }
                }
                post { actor(FindingLruCacheMoveToFrontTest::get, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

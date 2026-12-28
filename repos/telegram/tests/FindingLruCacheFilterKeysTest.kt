// Telegram-Android @4a0740dc — org.telegram.messenger.LruCache: put() updates the filter-key index `mapFilters`
// (a LinkedHashMap of ArrayLists) after it has left the cache's monitor (lines 103-113): get the image's list, create
// and put one if there is none, add the filter. Two puts of two filtered versions of one image ("a@1", "a@2") can
// both find no list; the second mapFilters.put replaces the first list, and one filter is lost from the index that
// ImageLoader.replaceImageInCacheInternal walks (getFilterKeys, ImageLoader.java:2953-2965).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLruCacheFilterKeysTest {
    private val f = LruCacheFixture(2)

    @Operation fun put(k: Int): String? = f.cache.put(LruCacheFixture.KEYS[k], "v")
    @Operation fun filters(): String = f.filters("a")

    // Two threads cache two filtered versions of image "a"; afterwards both filters are indexed: "1,2".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruCacheFilterKeysTest::put, 2) }
                    thread { actor(FindingLruCacheFilterKeysTest::put, 3) }
                }
                post { actor(FindingLruCacheFilterKeysTest::filters) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

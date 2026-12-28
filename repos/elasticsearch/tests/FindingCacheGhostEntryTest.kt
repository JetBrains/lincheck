// Elasticsearch 9.5.6 — org.elasticsearch.common.cache.Cache: invalidate(key) that removes an entry which a
// concurrent computeIfAbsent(key, loader) has stored in its segment but not yet linked into the LRU list issues no
// removal notification, and computeIfAbsent links the entry afterwards: the cache holds no mapping, yet count() stays 1.
// (put(key, value) has the same window; it is left out here only because it allocates a Java record,
// which the experimental checker cannot handle — see CacheTest for the put scenarios under the classic checker.)
import hunt.EsBootstrap
import org.elasticsearch.common.cache.Cache
import org.elasticsearch.common.cache.CacheBuilder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCacheGhostEntryTest {
    private val removals = RemovalCounter()
    private val loader = TimesTen()
    private val cache: Cache<Int, Int> = CacheBuilder.builder<Int, Int>().removalListener(removals).build()

    @Operation fun computeIfAbsent(key: Int): Int = cache.computeIfAbsent(key, loader)
    @Operation fun get(key: Int): Int? = cache.get(key)
    @Operation fun invalidate(key: Int) { cache.invalidate(key) }
    @Operation fun count(): Int = cache.count()

    /** `100 * INVALIDATED + 10 * REPLACED + EVICTED` removal notifications received so far. */
    @Operation fun notifications(): Int = removals.code()

    // One thread loads key 1, another invalidates it; afterwards the cache is inspected sequentially.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCacheGhostEntryTest::computeIfAbsent, 1) }
                    thread { actor(FindingCacheGhostEntryTest::invalidate, 1) }
                }
                post {
                    actor(FindingCacheGhostEntryTest::get, 1)
                    actor(FindingCacheGhostEntryTest::count)
                    actor(FindingCacheGhostEntryTest::notifications)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initializers must not run for the first time inside a checked execution.
            EsBootstrap.ensure()
            val warmUp = FindingCacheGhostEntryTest()
            warmUp.computeIfAbsent(1)
            warmUp.computeIfAbsent(1)
            warmUp.get(1)
            warmUp.get(2)
            warmUp.invalidate(1)
            warmUp.count()
            warmUp.notifications()
        }
    }
}

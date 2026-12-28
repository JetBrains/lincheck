// Undertow 2.4.4.Final — two concurrent add()s into an empty LRUCache of capacity 1 can each poll their own entry
// from the access queue and therefore evict nothing; both entries stay in the map with no node in the queue, and
// from then on every add() polls its own fresh entry again: the cache never evicts any more.
// add() (LRUCache.java:83-109): putIfAbsent, bumpAccess (offerLastAndReturnToken), then
//     if (cache.size() > maxEntries) { oldest = accessQueue.poll(); if (oldest != value) this.remove(oldest.key()); }
// LRUCache.java:34-35: "Eviction follows an LRU approach (oldest sampled entries are removed first) when the cache
// is out of capacity."; 54-57: "Max active entries that are present in the cache." private final int maxEntries;
// The two adds after the parallel part run alone: in every sequential order each add leaves one entry, so size()
// must return 1. Capacity 1, no expiry (no clock is read); keys from 2 upwards (see GUIDE-RUN2 §6).
import io.undertow.server.handlers.cache.LRUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLruCacheNoEvictionTest {
    private val cache = LRUCache<Int, Int>(1, LRUCache.MAX_AGE_NO_EXPIRY)

    @Operation fun add(k: Int) = cache.add(k, k * 10)

    /** The number of cached entries (a ConcurrentHashMap size; only called after the parallel part). */
    @Operation fun size(): Int = cache.keySet().size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruCacheNoEvictionTest::add, 2) }
                    thread { actor(FindingLruCacheNoEvictionTest::add, 3) }
                }
                post {
                    actor(FindingLruCacheNoEvictionTest::add, 4)
                    actor(FindingLruCacheNoEvictionTest::add, 5)
                    actor(FindingLruCacheNoEvictionTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

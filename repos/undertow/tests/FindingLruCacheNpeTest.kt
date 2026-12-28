// Undertow 2.4.4.Final — io.undertow.server.handlers.cache.LRUCache.add() throws NullPointerException when
// concurrent removals empty the access queue between its size check and its eviction poll.
// add() checks "cache.size() > maxEntries" and then evicts "accessQueue.poll()" without a null check:
//     CacheEntry<K, V> oldest = accessQueue.poll();
//     if (oldest != value) { this.remove(oldest.key()); }          (LRUCache.java:101-106)
// remove(key) takes the entry out of the map and its node out of the access queue (removeToken, 157-163).
// InMemorySessionManager polls the same kind of queue and does check for null (InMemorySessionManager.java:154-157).
// Capacity 1, no expiry (no clock is read); keys from 2 upwards (see GUIDE-RUN2 §6).
import io.undertow.server.handlers.cache.LRUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLruCacheNpeTest {
    private val cache = LRUCache<Int, Int>(1, LRUCache.MAX_AGE_NO_EXPIRY)

    @Operation fun add(k: Int) = cache.add(k, k * 10)
    @Operation fun remove(k: Int): Int? = cache.remove(k)

    // Entry 5 is cached. add(2) sees two entries and polls the queue to evict; remove(5) and remove(2)
    // take both nodes out of the queue before the poll.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingLruCacheNpeTest::add, 5) }
                parallel {
                    thread { actor(FindingLruCacheNpeTest::add, 2) }
                    thread {
                        actor(FindingLruCacheNpeTest::remove, 5)
                        actor(FindingLruCacheNpeTest::remove, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

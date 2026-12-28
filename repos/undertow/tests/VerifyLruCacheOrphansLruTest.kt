// Verifier's follow-up to F3 (Undertow 2.4.4.Final, io.undertow.server.handlers.cache.LRUCache, LRU mode).
// Question: after the race of FindingLruCacheNoEvictionTest leaves entries 2 and 3 in the map and none in the access
// queue, does anything bring the cache back to its capacity of 1?
// Post part, run by one thread: add(4), add(5) (kept, like the agent's test); four get(2) - the fourth makes the hit
// counter 5, so get re-queues entry 2 (LRUCache.java:124-127); add(6) and add(7) then evict again (2, then 6), but each
// add also inserts one entry, so the size stays at 4 and the never-requeued entries 3, 4, 5 stay for good.
// Expected in every sequential order: get(2) = null, get(3) = null, size() = 1.
import io.undertow.server.handlers.cache.LRUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLruCacheOrphansLruTest {
    private val cache = LRUCache<Int, Int>(1, LRUCache.MAX_AGE_NO_EXPIRY)

    @Operation fun add(k: Int) = cache.add(k, k * 10)
    @Operation fun get(k: Int): Int? = cache.get(k)

    /** The number of cached entries (a ConcurrentHashMap size; only called after the parallel part). */
    @Operation fun size(): Int = cache.keySet().size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyLruCacheOrphansLruTest::add, 2) }
                    thread { actor(VerifyLruCacheOrphansLruTest::add, 3) }
                }
                post {
                    actor(VerifyLruCacheOrphansLruTest::add, 4)
                    actor(VerifyLruCacheOrphansLruTest::add, 5)
                    actor(VerifyLruCacheOrphansLruTest::get, 2)
                    actor(VerifyLruCacheOrphansLruTest::get, 2)
                    actor(VerifyLruCacheOrphansLruTest::get, 2)
                    actor(VerifyLruCacheOrphansLruTest::get, 2)
                    actor(VerifyLruCacheOrphansLruTest::add, 6)
                    actor(VerifyLruCacheOrphansLruTest::add, 7)
                    actor(VerifyLruCacheOrphansLruTest::get, 2)
                    actor(VerifyLruCacheOrphansLruTest::get, 3)
                    actor(VerifyLruCacheOrphansLruTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

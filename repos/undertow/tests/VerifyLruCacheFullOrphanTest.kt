// Verifier's follow-up to F3 (Undertow 2.4.4.Final, io.undertow.server.handlers.cache.LRUCache): the race also hits
// a cache that is already full, not only an empty one.
// Capacity 1, holding 5. add(2) || add(3): both put and queue their entries (queue e5, e2, e3); add(3) polls e5 and
// evicts it; add(2) still sees 2 > 1 entries, polls e2 - its own - and keeps it (LRUCache.java:101-104).
// Entry 2 stays in the map with no queue node; later adds evict only queued entries, so the size never returns to 1.
// Expected in every sequential order: size() = 1 after add(4) and add(6).
import io.undertow.server.handlers.cache.LRUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLruCacheFullOrphanTest {
    private val cache = LRUCache<Int, Int>(1, LRUCache.MAX_AGE_NO_EXPIRY)

    @Operation fun add(k: Int) = cache.add(k, k * 10)

    /** The number of cached entries (a ConcurrentHashMap size; only called outside the parallel part). */
    @Operation fun size(): Int = cache.keySet().size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(VerifyLruCacheFullOrphanTest::add, 5) }
                parallel {
                    thread { actor(VerifyLruCacheFullOrphanTest::add, 2) }
                    thread { actor(VerifyLruCacheFullOrphanTest::add, 3) }
                }
                post {
                    actor(VerifyLruCacheFullOrphanTest::add, 4)
                    actor(VerifyLruCacheFullOrphanTest::add, 6)
                    actor(VerifyLruCacheFullOrphanTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

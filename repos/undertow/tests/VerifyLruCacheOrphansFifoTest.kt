// Verifier's follow-up to F3 (Undertow 2.4.4.Final, io.undertow.server.handlers.cache.LRUCache, FIFO mode as used by
// PathHandler(cacheSize), PathHandler.java:62).
// In FIFO mode get never re-queues an entry (LRUCache.java:124), so after the race of FindingLruCacheNoEvictionTest
// the access queue stays empty and every later add of a new key polls its own entry back and keeps it.
// Post part, run by one thread: add(4), add(5), five get(2) (the hit counter passes 5), add(6), add(7), size().
// Expected in every sequential order: get(2) = null and size() = 1.
import io.undertow.server.handlers.cache.LRUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLruCacheOrphansFifoTest {
    private val cache = LRUCache<Int, Int>(1, LRUCache.MAX_AGE_NO_EXPIRY, true)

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
                    thread { actor(VerifyLruCacheOrphansFifoTest::add, 2) }
                    thread { actor(VerifyLruCacheOrphansFifoTest::add, 3) }
                }
                post {
                    actor(VerifyLruCacheOrphansFifoTest::add, 4)
                    actor(VerifyLruCacheOrphansFifoTest::add, 5)
                    actor(VerifyLruCacheOrphansFifoTest::get, 2)
                    actor(VerifyLruCacheOrphansFifoTest::get, 2)
                    actor(VerifyLruCacheOrphansFifoTest::get, 2)
                    actor(VerifyLruCacheOrphansFifoTest::get, 2)
                    actor(VerifyLruCacheOrphansFifoTest::get, 2)
                    actor(VerifyLruCacheOrphansFifoTest::add, 6)
                    actor(VerifyLruCacheOrphansFifoTest::add, 7)
                    actor(VerifyLruCacheOrphansFifoTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

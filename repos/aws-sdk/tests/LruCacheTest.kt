// aws-sdk-java-v2 utils 2.60.1 — LruCache of capacity 1, checked for linearizability.
// Class Javadoc: "A thread-safe LRU (Least Recently Used) cache implementation ... When the cache is full, a new
// value will push out the least recently used value. When the cache is queried for an already stored value (cache
// hit), this value is moved to the back of the queue". get() puts the entry into a ConcurrentHashMap with
// computeIfAbsent and only then, under `listLock`, links it into the LRU list and evicts while
// `cache.size() > maxCacheSize` counts the map (LruCache.java:69-82, 151-165).
// The value of key k is "k#n": the n-th call of the value function for k, so a miss is visible in the results.
// size() is left out (it counts the map, including entries not linked yet).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.cache.lru.LruCache
import java.util.concurrent.atomic.AtomicIntegerArray

/** An LruCache whose values count the calls of the value function per key (keys 2..4; hash code 1 is avoided). */
class CountingLruCache(maxSize: Int) {
    private val calls = AtomicIntegerArray(8)
    val cache: LruCache<Int, String> = LruCache.builder<Int, String> { k -> "$k#${calls.incrementAndGet(k)}" }
        .maxSize(maxSize)
        .build()
}

class LruCacheTest {
    private val cache = CountingLruCache(1).cache

    @Operation fun get(k: Int): String = cache.get(k)
    @Operation fun evictAll(): String = cache.evictAll().joinToString(",")

    // The first version ran 8 random scenarios of 1000 executions: no checker finished in 120 s; classic found a
    // failure in random scenario 4 and was minimizing it at the timeout (out/logs/first-version/). This version runs
    // that scenario and one hit-against-evictAll scenario as custom scenarios, which are never minimized.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(LruCacheTest::evictAll) }
                parallel {
                    thread {
                        actor(LruCacheTest::get, 2)
                        actor(LruCacheTest::get, 2)
                    }
                    thread {
                        actor(LruCacheTest::evictAll)
                        actor(LruCacheTest::get, 3)
                    }
                }
                post { actor(LruCacheTest::evictAll) }
            }
            addCustomScenario {
                initial { actor(LruCacheTest::get, 2) }
                parallel {
                    thread { actor(LruCacheTest::get, 2) }
                    thread { actor(LruCacheTest::evictAll) }
                }
                post { actor(LruCacheTest::evictAll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}

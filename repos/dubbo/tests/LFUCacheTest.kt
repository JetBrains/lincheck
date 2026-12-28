// Apache Dubbo 3.3.7 (dubbo-common) — org.apache.dubbo.common.utils.LFUCache, the store of the "lfu" result
// cache (org.apache.dubbo.cache.support.lfu.LfuCache in dubbo-filter-cache), which request threads share.
//
// Every structural change runs under one ReentrantLock, but three kinds of accesses happen outside it:
//  - put/get/remove read `node.value` *after* unlocking (LFUCache.java:96, 113, 128), a plain field that
//    put(existingKey, v) writes under the lock (line 82);
//  - getSize() reads the plain field `curSize` without the lock (line 162; written under the lock at 86, 108).
// The class has no Javadoc on thread safety at all, so the tests only check what its use implies:
// get/remove return a value that was put for that key, as if the operations ran one after another.
import org.apache.dubbo.common.utils.LFUCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading happens here, on the plain JVM, before a checker is attached.
private fun warmUpLfuCache() {
    val cache = LFUCache<Int, Int>(2, 0.5f)
    cache.put(1, 1); cache.put(2, 2); cache.get(1); cache.put(3, 3); cache.put(3, 4); cache.remove(3); cache.getSize()
}

/**
 * Random scenarios over the locked operations. `put` returns nothing here: LFUCache.put returns `node.value`
 * read after the unlock, which is undocumented and can be another thread's value even under plain interleavings.
 */
@Param(name = "key", gen = IntGen::class, conf = "1:3")
class LFUCacheTest {
    // capacity 2, eviction factor 0.5: inserting a third key evicts least-frequently-used entries
    private val cache = LFUCache<Int, Int>(2, 0.5f)

    @Operation fun put(@Param(name = "key") key: Int, value: Int) { cache.put(key, value) }
    @Operation fun get(@Param(name = "key") key: Int): Int? = cache.get(key)
    @Operation fun remove(@Param(name = "key") key: Int): Int? = cache.remove(key)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() { warmUpLfuCache(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpLfuCache(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpLfuCache(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * getSize() against a concurrent put: one thread reads the size twice while another inserts the first entry.
 * Under plain interleavings the size can only grow (0 0, 0 1 or 1 1); the two reads are plain and unordered
 * with the write, so the relaxed model also allows the second read to be older than the first (1 0).
 */
class LFUCacheSizeTest {
    private val cache = LFUCache<Int, Int>(2, 0.5f)

    @Operation fun put(key: Int, value: Int) { cache.put(key, value) }
    @Operation fun size(): Int = cache.getSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(LFUCacheSizeTest::put, 1, 1) }
                    thread { actor(LFUCacheSizeTest::size); actor(LFUCacheSizeTest::size) }
                }
            }
        }
    }

    @Test fun classic() { warmUpLfuCache(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpLfuCache(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpLfuCache(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

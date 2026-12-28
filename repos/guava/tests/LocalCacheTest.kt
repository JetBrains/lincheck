// Guava 33.8.0-jre — com.google.common.cache.LocalCache (CacheBuilder.build().asMap()).
//
// Contract (Cache.asMap): "Returns a view of the entries stored in this cache as a thread-safe map.
// Modifications made to the map directly affect the cache."
// Readers are lock-free: they read the segment's volatile `count`, the volatile `table`, the
// AtomicReferenceArray slot and the entry's volatile value reference; writers hold the segment lock.
import com.google.common.cache.CacheBuilder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

/**
 * Map operations of a cache with one segment whose table starts with one bucket, so that three keys make
 * the segment grow twice (table of 2, then 4) and share buckets while lock-free readers run.
 * `size()` (approximate), `containsValue` and iteration (weakly consistent) are left out.
 */
@Param(name = "key", gen = IntGen::class, conf = "0:2")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class LocalCacheAsMapTest {
    private val map: ConcurrentMap<Int, Int> =
        CacheBuilder.newBuilder().concurrencyLevel(1).initialCapacity(1).build<Int, Int>().asMap()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map[k]
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * `isEmpty()` of a cache with two segments while another thread moves the only entries between them.
 *
 * LocalCache.isEmpty() reads every segment's `count` (volatile) and `modCount` (plain) twice and compares the
 * modCount sums "to avoid mis-reporting when elements are concurrently added and removed in one segment while
 * checking another, in which case the table was never actually empty at any point" (source comment).
 *
 * With two segments, key 1 lives in segment 0 and key 0 in segment 1 (LocalCache.rehash, top bit of the hash).
 * The writer keeps at least one key in the cache at every moment; the reader calls isEmpty() once.
 * The second scenario swaps the keys, in case the first one has the segments the other way round.
 */
class LocalCacheIsEmptyTest {
    private val map: ConcurrentMap<Int, Int> =
        CacheBuilder.newBuilder().concurrencyLevel(2).build<Int, Int>().asMap()

    @Operation fun put(k: Int): Int? = map.put(k, k)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun isEmpty(): Boolean = map.isEmpty()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial { actor(LocalCacheIsEmptyTest::put, 0) }
                parallel {
                    thread {
                        actor(LocalCacheIsEmptyTest::put, 1)
                        actor(LocalCacheIsEmptyTest::remove, 0)
                        actor(LocalCacheIsEmptyTest::put, 0)
                        actor(LocalCacheIsEmptyTest::remove, 1)
                        actor(LocalCacheIsEmptyTest::put, 1)
                        actor(LocalCacheIsEmptyTest::remove, 0)
                    }
                    thread { actor(LocalCacheIsEmptyTest::isEmpty) }
                }
            }
            addCustomScenario {
                initial { actor(LocalCacheIsEmptyTest::put, 1) }
                parallel {
                    thread {
                        actor(LocalCacheIsEmptyTest::put, 0)
                        actor(LocalCacheIsEmptyTest::remove, 1)
                        actor(LocalCacheIsEmptyTest::put, 1)
                        actor(LocalCacheIsEmptyTest::remove, 0)
                        actor(LocalCacheIsEmptyTest::put, 0)
                        actor(LocalCacheIsEmptyTest::remove, 1)
                    }
                    thread { actor(LocalCacheIsEmptyTest::isEmpty) }
                }
            }
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

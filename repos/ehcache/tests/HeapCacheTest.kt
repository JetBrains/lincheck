// Ehcache 3.12.0 — a heap-only cache (UserManagedCacheBuilder, ResourcePoolsBuilder.heap(100), no expiry,
// a fixed TimeSource): org.ehcache.core.Ehcache over org.ehcache.impl.internal.store.heap.OnHeapStore over the
// ConcurrentHashMap fork, checked for linearizability under sequential consistency and under the relaxed JMM.
// Cache Javadoc: "a Cache can evict (remove) a mapping at any point in time" — so a missing mapping is allowed by
// the contract; with at most three keys in a cache of 100 entries nothing is ever evicted here.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class HeapCacheTest {
    private val cache = heapCache(true)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int) = cache.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = cache.get(k)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = cache.containsKey(k)
    @Operation fun remove(@Param(name = "key") k: Int) = cache.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = cache.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = cache.replace(k, v)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = cache.remove(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

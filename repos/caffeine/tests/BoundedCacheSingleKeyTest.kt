// Caffeine 3.3.1 — BoundedLocalCache (Caffeine.newBuilder().maximumSize(..)) through Cache and Cache.asMap(),
// checked for linearizability under sequential consistency and under the relaxed Java memory model.
// The maximum size (100) is never reached, so no eviction takes place: only the map semantics is tested.
// Observations across two entries are the subject of FindingBoundedCacheStoreBufferingTest.
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private fun boundedCache(): Cache<Int, Int> =
    Caffeine.newBuilder().maximumSize(100).executor(sameThread).build()

/** A single key: every operation works on the same entry (or on its successor after a removal). */
@Param(name = "key", gen = IntGen::class, conf = "1:1")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class BoundedCacheSingleKeyTest {
    private val cache = boundedCache()
    private val map = cache.asMap()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = cache.getIfPresent(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 600
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CaffeineWarmUp.ensure() } }
}

// komi-store @19eb7447 — zed.rainxch.core.data.cache.CacheManager: the app's two-level response cache, a HashMap
// in memory (`memoryCache`, guarded by the Mutex `memoryCacheMutex`, lines 28-32) in front of the Room table
// `cache_entries` (CacheDao). A memory miss reads the row (line 69) and copies it into memory under the Mutex
// (lines 70-73); `invalidate` and `clearAll` drop the memory entry and then the row (lines 145-153).
// Random scenarios over get/getStale/invalidate/clearAll; the table holds rows for k2 and k3, memory is empty
// (the state after an app start). `put` is left out: it writes `now() + ttl` (lines 104-109), a wall-clock value
// that sc/jmm cannot replay (spotube G1). Suspend operations: no post part allowed, so operationsAfter = 0.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import zed.rainxch.core.data.cache.CacheManager

/** A cache over a table that holds k2 = "v2" and k3 = "v3" (JSON strings, as `put<String>` stores them). */
fun cacheWithTwoRows(): CacheManager {
    val dao = FakeCacheDao()
    dao.seed("k2", "\"v2\"")
    dao.seed("k3", "\"v3\"")
    return CacheManager(dao) // appScope = null: no periodic cleanup coroutine (lines 34-41)
}

/** Loads the classes and kotlinx.serialization's serializer cache on a plain thread before the checker starts. */
fun warmUpCache() {
    val cache = cacheWithTwoRows()
    runBlocking {
        val first = cache.get<String>("k2")
        cache.invalidate("k2")
        println("warm-up: get(k2)=$first, after invalidate get(k2)=${cache.get<String>("k2")} getStale(k3)=${cache.getStale<String>("k3")}")
        cache.clearAll()
    }
}

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class CacheManagerTest {
    private val cache = cacheWithTwoRows()

    @Operation suspend fun get(@Param(name = "key") k: Int): String? = cache.get<String>("k$k")

    @Operation suspend fun getStale(@Param(name = "key") k: Int): String? = cache.getStale<String>("k$k")

    @Operation suspend fun invalidate(@Param(name = "key") k: Int) = cache.invalidate("k$k")

    @Operation suspend fun clearAll() = cache.clearAll()

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 0
        }
    }

    @Test fun classic() { warmUpCache(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpCache(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpCache(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

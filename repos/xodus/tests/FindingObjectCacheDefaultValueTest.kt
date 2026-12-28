// xodus-utils 2.0.1 — ConcurrentObjectCache: getObject() returns null for a key that is in the cache all along,
// while another thread overwrites it. cacheObject() publishes `new CacheEntry<>(key, x)` with a plain array store
// (ConcurrentObjectCache.java:73); the reader loads the entry (line 122), sees its final `key` and the default null
// of its non-final `value` field (lines 143-149): the minimized form of the ConcurrentObjectCacheTest.jmm failure.
import jetbrains.exodus.core.dataStructures.NonAdjustableConcurrentObjectCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingObjectCacheDefaultValueTest {
    private val cache = NonAdjustableConcurrentObjectCache<Int, Int>(16, 2)

    @Operation
    fun put(k: Int, v: Int) { cache.cacheObject(k, v) }

    @Operation
    fun get(k: Int): Int? = cache.getObject(k)

    // Key 2 is cached with value 3; one thread reads it while another overwrites it with 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingObjectCacheDefaultValueTest::put, 2, 3) }
                parallel {
                    thread { actor(FindingObjectCacheDefaultValueTest::get, 2) }
                    thread { actor(FindingObjectCacheDefaultValueTest::put, 2, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { XodusWarmUp.ensure() } }
}

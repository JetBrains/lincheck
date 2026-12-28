// xodus-utils 2.0.1 — ConcurrentObjectCache (through the library's NonAdjustableConcurrentObjectCache, which only
// drops the SharedTimer hit-rate task): a lock-free cache over a plain array of entries. cacheObject() stores a
// new CacheEntry(key, value) into a slot with a plain array store; getObject() reads the slots with plain loads.
// Size 16 with 2 generations gives 7 buckets of 2 slots; keys 1, 2, 3 fall into the buckets at slots 2, 4, 6,
// so these keys never evict each other and the cache behaves like a map in every sequential run.
// tryKey() (which swaps entries between generations) and remove() are left out: they are not atomic by design
// ("in concurrent environment we can't definitely know if a value is pushed out from the cache", line 74).
import jetbrains.exodus.core.dataStructures.NonAdjustableConcurrentObjectCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ConcurrentObjectCacheTest {
    private val cache = NonAdjustableConcurrentObjectCache<Int, Int>(16, 2)

    @Operation
    fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int) { cache.cacheObject(k, v) }

    @Operation
    fun get(@Param(name = "key") k: Int): Int? = cache.getObject(k)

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

    companion object { init { XodusWarmUp.ensure() } }
}

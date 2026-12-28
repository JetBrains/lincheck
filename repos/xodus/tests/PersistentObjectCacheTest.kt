// xodus-utils 2.0.1 — PersistentObjectCache: a two-generation LRU cache built from two PersistentLinkedHashMaps.
// Every operation clones the current root, changes the clone, and publishes it with a compare-and-set of an
// AtomicReference (PersistentObjectCache.java:89-198). Size 16: each generation holds up to 8 keys, so keys 2..4
// are never evicted and the cache behaves like a map in every sequential run.
// Keys 2..4, not 1: Lincheck turns hashCode() == 1 of an object created in the test (the PersistentHashMap.Entry
// of key 1) into 0 (RESULT.md, "Tool gaps"). The first run used keys 1..3 (log kept as *.keys1-3.log).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class PersistentObjectCacheTest {
    private val cache = NonAdjustablePersistentObjectCache<Int, Int>(16)

    @Operation
    fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int) = cache.put(k, v)

    @Operation
    fun get(@Param(name = "key") k: Int): Int? = cache.get(k)

    @Operation
    fun remove(@Param(name = "key") k: Int): Int? = cache.remove(k)

    // Each operation allocates and clones a few persistent trees: fewer, cheaper scenarios than the other tests.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 400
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

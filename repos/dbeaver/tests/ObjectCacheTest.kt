// DBeaver @aec07813 — org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache (through SimpleObjectCache): the base
// of every metadata cache (tables, columns, schemas, ...). All its methods lock the private cacheSync monitor.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class ObjectCacheTest {
    private val cache = MergingCache()

    init {
        CacheWarmup.touch()
    }

    /** cacheObject: what a DDL command does after creating an object. */
    @Operation fun put(@Param(name = "key") k: Int, @Param(gen = IntGen::class, conf = "1:2") v: Int) =
        cache.cacheObject(Obj("t$k", v))

    @Operation fun get(@Param(name = "key") k: Int): String? = cache.getCachedObject("t$k")?.toString()

    /** getCachedObjects, iterated by the caller (getAllObjects returns the same list). */
    @Operation fun list(): String = describe(cache.getCachedObjects())

    /** A refresh: loadObjects read t2 and t3 from the database and merges them (mergeCache). */
    @Operation fun reload() = cache.merge(arrayListOf(Obj("t2", 9), Obj("t3", 9)))

    @Operation fun clear() = cache.clearCache()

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
}

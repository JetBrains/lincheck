// DBeaver @aec07813 — AbstractObjectCache.mergeCache builds the merged list under cacheSync, releases it, and only then
// installs the list with setCache. An object cached in between is dropped, although mergeCache promises to keep
// already cached objects with the same name "because they might be referenced somewhere".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCacheMergeLostTest {
    private val cache = MergingCache()

    init {
        CacheWarmup.touch()
    }

    @Operation fun put(k: Int, v: Int) = cache.cacheObject(Obj("t$k", v))
    @Operation fun list(): String = describe(cache.getCachedObjects())
    /** loadObjects read t2 and t3 from the database (version 9) and merges them. */
    @Operation fun reload() = cache.merge(arrayListOf(Obj("t2", 9), Obj("t3", 9)))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingCacheMergeLostTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingCacheMergeLostTest::reload) }
                    thread { actor(FindingCacheMergeLostTest::put, 3, 1) }
                }
                post { actor(FindingCacheMergeLostTest::list) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

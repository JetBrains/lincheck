// DBeaver @aec07813 — AbstractObjectCache.getCachedObjects returns the cache's own ArrayList; the caller iterates it
// after cacheSync is released, so a concurrent cacheObject makes the iteration throw ConcurrentModificationException.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCacheIterationTest {
    private val cache = MergingCache()

    init {
        CacheWarmup.touch()
    }

    @Operation fun put(k: Int, v: Int) = cache.cacheObject(Obj("t$k", v))
    @Operation fun list(): String = describe(cache.getCachedObjects())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingCacheIterationTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingCacheIterationTest::list) }
                    thread { actor(FindingCacheIterationTest::put, 3, 1) }
                }
                post { actor(FindingCacheIterationTest::list) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

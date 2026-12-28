// Verifier's variant of FindingCacheIterationTest: the iteration is the library's own, AbstractObjectCache.getTypedObjects
// (AbstractObjectCache.java:78-87), which loops over getAllObjects -> getCachedObjects, the cache's live ArrayList,
// without cacheSync. Same stack as the user report in dbeaver/dbeaver#17175 (getTypedObjects:81).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.jkiss.dbeaver.model.net.ssh.NoMonitor
import org.junit.Test

class FindingCacheTypedObjectsTest {
    private val cache = MergingCache()
    private val monitor = NoMonitor()

    init {
        CacheWarmup.touch()
    }

    @Operation fun put(k: Int, v: Int) = cache.cacheObject(Obj("t$k", v))
    @Operation fun typed(): String = describe(cache.getTypedObjects(monitor, null, Obj::class.java))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingCacheTypedObjectsTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingCacheTypedObjectsTest::typed) }
                    thread { actor(FindingCacheTypedObjectsTest::put, 3, 1) }
                }
                post { actor(FindingCacheTypedObjectsTest::typed) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

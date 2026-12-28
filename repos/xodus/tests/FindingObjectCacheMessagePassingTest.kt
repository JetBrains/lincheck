// xodus-utils 2.0.1 — ConcurrentObjectCache: a reader that finds the second of two puts can miss the first one.
// Both puts publish their entry with a plain array store (ConcurrentObjectCache.java:78) and getObject reads the
// slots with plain loads (line 122): message passing over plain accesses.
import jetbrains.exodus.core.dataStructures.NonAdjustableConcurrentObjectCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingObjectCacheMessagePassingTest {
    private val cache = NonAdjustableConcurrentObjectCache<Int, Int>(16, 2)

    @Operation
    fun put(k: Int, v: Int) { cache.cacheObject(k, v) }

    @Operation
    fun get(k: Int): Int? = cache.getObject(k)

    // Keys 1 and 2 live in different buckets (slots 2 and 4): neither put can evict the other key.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingObjectCacheMessagePassingTest::put, 1, 1)
                        actor(FindingObjectCacheMessagePassingTest::put, 2, 2)
                    }
                    thread {
                        actor(FindingObjectCacheMessagePassingTest::get, 2)
                        actor(FindingObjectCacheMessagePassingTest::get, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { XodusWarmUp.ensure() } }
}

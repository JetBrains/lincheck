// Caffeine 3.3.1 — BoundedLocalCache: two threads each overwrite one entry and then read the other one;
// both reads miss the other thread's completed put().
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBoundedCacheStoreBufferingTest {
    private val cache: Cache<Int, Int> = Caffeine.newBuilder().maximumSize(100).executor(sameThread).build()

    @Operation fun put(k: Int, v: Int): Int? = cache.asMap().put(k, v)
    @Operation fun get(k: Int): Int? = cache.getIfPresent(k)

    // Both keys are present. Each thread replaces the value of its own key and then reads the other key.
    // In every sequential order at least one of the two reads follows the other thread's put().
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial {
                    actor(FindingBoundedCacheStoreBufferingTest::put, 1, 1)
                    actor(FindingBoundedCacheStoreBufferingTest::put, 2, 1)
                }
                parallel {
                    thread {
                        actor(FindingBoundedCacheStoreBufferingTest::put, 1, 2)
                        actor(FindingBoundedCacheStoreBufferingTest::get, 2)
                    }
                    thread {
                        actor(FindingBoundedCacheStoreBufferingTest::put, 2, 2)
                        actor(FindingBoundedCacheStoreBufferingTest::get, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CaffeineWarmUp.ensure() } }
}

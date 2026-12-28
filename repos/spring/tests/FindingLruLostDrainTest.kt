// spring-core 7.0.10 — ConcurrentLruCache(capacity 1): two concurrent cache misses, then a cache hit.
// A pending eviction is announced with drainStatus.lazySet(REQUIRED); the next read has to run it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.ConcurrentLruCache

class FindingLruLostDrainTest {
    private val cache = ConcurrentLruCache<Int, Int>(1) { key -> key * 10 }

    @Operation fun get(k: Int): Int = cache.get(k)
    @Operation fun size(): Int = cache.size()

    // After the two misses one entry has to go. If its eviction is still pending, get(2) (a hit, or a
    // miss that adds the key again) drains it: size() is called on a quiescent cache and must be 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruLostDrainTest::get, 1) }
                    thread { actor(FindingLruLostDrainTest::get, 2) }
                }
                post { actor(FindingLruLostDrainTest::get, 2); actor(FindingLruLostDrainTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

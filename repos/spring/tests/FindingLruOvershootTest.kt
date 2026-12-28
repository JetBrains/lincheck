// spring-core 7.0.10 — ConcurrentLruCache(capacity 1): a cache miss races with remove() of the same key
// and a second miss. With nothing left to drain, the cache must not hold more than `capacity` entries.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.ConcurrentLruCache

class FindingLruOvershootTest {
    private val cache = ConcurrentLruCache<Int, Int>(1) { key -> key * 10 }

    @Operation fun get(k: Int): Int = cache.get(k)
    @Operation fun remove(k: Int): Boolean = cache.remove(k)
    @Operation fun size(): Int = cache.size()

    // get(3) in the post part runs any drain that is still pending (as a hit) or re-adds the key and
    // evicts (as a miss); either way size() is then called on a quiescent cache and must be 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingLruOvershootTest::get, 1) }
                parallel {
                    thread { actor(FindingLruOvershootTest::get, 2) }
                    thread { actor(FindingLruOvershootTest::remove, 2); actor(FindingLruOvershootTest::get, 3) }
                }
                post { actor(FindingLruOvershootTest::get, 3); actor(FindingLruOvershootTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

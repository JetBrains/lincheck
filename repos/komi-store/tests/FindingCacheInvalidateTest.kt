// komi-store @19eb7447 — CacheManager: a get that overlaps an invalidate puts the invalidated value back.
// The table holds k2 = "v2"; memory is empty. A get(k2) misses memory and reads the row (line 69); invalidate(k2)
// drops the memory entry and then the row (lines 145-148). If the get copies its row into memory (lines 70-73)
// after the invalidate, memory holds "v2" again, and the row is gone.
// Scenario 1: T1 reads k2 twice; T2 invalidates k2. Observed: T1's second get returns "v2" although T2's
//   invalidate finished before it started (Lincheck's classic checker verifies real-time order).
// Scenario 2, the same without relying on real-time order: T2 invalidates k2 and reads it back in its own thread.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

class FindingCacheInvalidateTest {
    private val cache = cacheWithTwoRows()

    @Operation suspend fun get(k: Int): String? = cache.get<String>("k$k")

    @Operation suspend fun invalidate(k: Int) = cache.invalidate("k$k")

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingCacheInvalidateTest::get, 2)
                        actor(FindingCacheInvalidateTest::get, 2)
                    }
                    thread { actor(FindingCacheInvalidateTest::invalidate, 2) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(FindingCacheInvalidateTest::get, 2) }
                    thread {
                        actor(FindingCacheInvalidateTest::invalidate, 2)
                        actor(FindingCacheInvalidateTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpCache(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpCache(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpCache(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

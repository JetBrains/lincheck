// spring-core 7.0.10 — org.springframework.util.ConcurrentLruCache, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.ConcurrentLruCache

/**
 * The capacity is far above the key range, so nothing is ever evicted and the cache has to behave as a
 * linearizable get-or-generate map. (Eviction is amortized — "read and write operations are internally
 * recorded in dedicated buffers, then drained at chosen times" — and is checked separately on
 * quiescent states.) Every operation still goes through the read buffers (`lazySet`), the write queue,
 * the drain status (`lazySet`) and the eviction queue.
 *
 * The generator is a pure function of the key: `get` returns "the cached or newly generated value".
 * `size()` is `ConcurrentHashMap.size()`, an estimate under concurrent updates, and is left out.
 */
@Param(name = "key", gen = IntGen::class, conf = "1:3")
class ConcurrentLruCacheTest {
    private val cache = ConcurrentLruCache<Int, Int>(100) { key -> key * 10 }

    @Operation fun get(@Param(name = "key") k: Int): Int = cache.get(k)
    @Operation fun contains(@Param(name = "key") k: Int): Boolean = cache.contains(k)
    @Operation fun remove(@Param(name = "key") k: Int): Boolean = cache.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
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

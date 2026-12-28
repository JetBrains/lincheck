// Ehcache 3.12.0 — org.ehcache.impl.internal.concurrent.ConcurrentHashMap, the JSR166 map that backs OnHeapStore,
// checked for linearizability under sequential consistency and under the relaxed Java memory model.
// The fork reads table slots with a plain Unsafe.getObject (tabAt, ConcurrentHashMap.java:789; the JDK uses an
// acquire load) and writes them by CAS (794) or, under the bin lock, with putObjectVolatile (798).
// Default capacity (16 bins): the keys 2..4 land in three different bins and the table never resizes;
// resizing is the subject of ChmResizeTest. size(), iterators, bulk operations and getEvictionCandidate
// (a sample, documented as "the preferred entry to evict based on a sample") are left out.
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ChmMapTest {
    private val map = ConcurrentHashMap<Int, Int>()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)

    /** Inserts v when the key is absent and removes the mapping when it is present (the path OnHeapStore uses). */
    @Operation fun compute(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        map.compute(k) { _, old -> if (old == null) v else null }

    /** Removes the whole bin of k's hash; with 16 bins and keys 2..4 that is exactly k's mapping. */
    @Operation fun removeAllWithHash(@Param(name = "key") k: Int): List<String> =
        map.removeAllWithHash(k.hashCode()).map { "${it.key}=${it.value}" }.sorted()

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

    companion object { init { EhcacheWarmUp.ensure() } }
}

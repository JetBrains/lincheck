// Apache Groovy 5.1.4 — org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap (a copy of the JSR-166-derived
// segmented map with weak/soft/strong keys and values), the base of ManagedIdentityConcurrentMap.
// Reads take no lock: volatile `count`, volatile `table`, plain array slots, final `next`, volatile `valueRef`.
// Strong keys and values keep the garbage collector out of the test; equality (not identity) comparison, because the
// checker makes System.identityHashCode constant.
// One segment of capacity 2 and load factor 0.75 (threshold 1): the third insertion rehashes.
import org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap
import org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Keys from 2 upwards: the checker turns a hash code of 1 into 0 (GUIDE-RUN2.md §6).
@Param(name = "key", gen = IntGen::class, conf = "2:5")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class ConcurrentReferenceHashMapTest {
    private val map = ConcurrentReferenceHashMap<Int, Int>(2, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun applyIfAbsent(@Param(name = "key") k: Int): Int? = map.applyIfAbsent(k) { it * 10 }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            // Two operations before the parallel part make a rehash during the parallel part likely.
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the map's classes once, outside the model checker.
        init {
            val warm = ConcurrentReferenceHashMap<Int, Int>(2, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)
            for (k in 2..5) warm.put(k, k)
            check(warm.get(2) == 2 && warm.remove(3) == 3 && warm.applyIfAbsent(3) { it * 10 } == 30)
        }
    }
}

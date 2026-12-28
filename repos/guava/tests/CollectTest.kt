// Guava 33.8.0-jre — com.google.common.collect: ConcurrentHashMultiset and MapMakerInternalMap.
import com.google.common.collect.ConcurrentHashMultiset
import com.google.common.collect.MapMaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

/**
 * ConcurrentHashMultiset: "A multiset that supports concurrent modifications and that provides atomic versions
 * of most Multiset operations (exceptions where noted)."
 * Built from a ConcurrentHashMap of AtomicInteger counters (CAS only, no relaxed accesses).
 * `size()` ("it is undefined which (if any) of these modifications will be reflected in the result"),
 * `clear()` and the views are left out.
 */
@Param(name = "element", gen = IntGen::class, conf = "1:2")
@Param(name = "occurrences", gen = IntGen::class, conf = "1:2")
@Param(name = "count", gen = IntGen::class, conf = "0:2")
class ConcurrentHashMultisetTest {
    private val multiset = ConcurrentHashMultiset.create<Int>()

    @Operation fun add(@Param(name = "element") e: Int, @Param(name = "occurrences") n: Int): Int = multiset.add(e, n)
    @Operation fun remove(@Param(name = "element") e: Int, @Param(name = "occurrences") n: Int): Int = multiset.remove(e, n)
    @Operation fun removeExactly(@Param(name = "element") e: Int, @Param(name = "occurrences") n: Int): Boolean =
        multiset.removeExactly(e, n)
    @Operation fun setCount(@Param(name = "element") e: Int, @Param(name = "count") c: Int): Int = multiset.setCount(e, c)
    @Operation fun setCountIf(
        @Param(name = "element") e: Int, @Param(name = "count") expected: Int, @Param(name = "count") c: Int
    ): Boolean = multiset.setCount(e, expected, c)
    @Operation fun count(@Param(name = "element") e: Int): Int = multiset.count(e)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 20
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * MapMakerInternalMap, the custom hash table behind `MapMaker.weakKeys()/weakValues()`, `Interners` and the
 * lazy `Striped` variants: lock-free reads that "must first read the count field" (volatile), writes under
 * the segment lock.
 * MapMaker: "The returned map ... supports all optional operations of the ConcurrentMap interface."
 * Weak values with small boxed integers as values: they are cached by Integer.valueOf and therefore never
 * collected, so no reference is ever cleared and the map behaves deterministically.
 * One segment whose table starts with one bucket: three keys make it grow twice.
 */
@Param(name = "key", gen = IntGen::class, conf = "0:2")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class MapMakerWeakValuesMapTest {
    private val map: ConcurrentMap<Int, Int> =
        MapMaker().concurrencyLevel(1).initialCapacity(1).weakValues().makeMap<Int, Int>()

    init {
        check(map.javaClass.simpleName == "MapMakerInternalMap") { map.javaClass.name }
    }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map[k]
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

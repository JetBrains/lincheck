// HBase 2.6.7 (hbase-common) — CopyOnWriteArrayMap, a sorted-array ConcurrentNavigableMap, checked for
// linearizability under sequential consistency and under the relaxed Java memory model.
// Writers are synchronized and publish a fresh ArrayHolder (final fields, a new or cloned COWEntry[] array) through
// the volatile `holder` field; readers take no lock and read the array slots and the COWEntry's non-final key/value
// fields with plain loads.
import org.apache.hadoop.hbase.types.CopyOnWriteArrayMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "2:4")
class CopyOnWriteArrayMapTest {
    private val map = CopyOnWriteArrayMap<Int, Int>()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun firstKey(): Int? = map.firstKey()
    @Operation fun ceilingKey(@Param(name = "key") k: Int): Int? = map.ceilingKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A reader of a holder that is being replaced by an insert and then by a remove.
            addCustomScenario {
                initial { actor(CopyOnWriteArrayMapTest::put, 3, 3) }
                parallel {
                    thread { actor(CopyOnWriteArrayMapTest::put, 2, 2); actor(CopyOnWriteArrayMapTest::remove, 3) }
                    thread { actor(CopyOnWriteArrayMapTest::get, 2); actor(CopyOnWriteArrayMapTest::firstKey) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the map's classes once, outside the model checker.
        init {
            val warm = CopyOnWriteArrayMap<Int, Int>()
            warm.put(3, 3); warm.putIfAbsent(2, 2); warm.put(3, 4)
            check(warm.get(3) == 4 && warm.firstKey() == 2 && warm.ceilingKey(3) == 3 && warm.remove(2) == 2)
        }
    }
}

// Apache Artemis 2.57.0 — ConcurrentLongHashMap (the BookKeeper-style map: one StampedLock per section,
// open addressing in plain long[] / Object[] arrays). get() reads the slots in optimistic mode and checks
// validate(stamp); put/remove/rehash hold the write lock; rehash swaps the plain `keys` / `values` arrays and then
// publishes the new capacity with lazySet.
// One section, expectedItems = 2: capacity 4, resize threshold 2, so the third key triggers a rehash to capacity 8.
// Keys 1, 2 and 3 all hash to bucket 0 of the 4-slot table (probe chain 0, 1, 2).
import org.apache.activemq.artemis.utils.collections.ConcurrentLongHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class LongHashMapTest {
    private val map = ConcurrentLongHashMap<Int>(2, 1)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k.toLong(), v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k.toLong())
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // 1. Readers of two present keys while a put of a third key rehashes the table (capacity 4 -> 8).
            addCustomScenario {
                initial { actor(LongHashMapTest::put, 1, 1); actor(LongHashMapTest::put, 2, 2) }
                parallel {
                    thread { actor(LongHashMapTest::put, 3, 3) }
                    thread { actor(LongHashMapTest::get, 2); actor(LongHashMapTest::get, 1) }
                }
                post { actor(LongHashMapTest::get, 3) }
            }
            // 2. A reader of a key that is overwritten and then removed (the slot becomes Empty or Deleted).
            addCustomScenario {
                initial { actor(LongHashMapTest::put, 1, 1); actor(LongHashMapTest::put, 2, 2) }
                parallel {
                    thread { actor(LongHashMapTest::put, 2, 3); actor(LongHashMapTest::remove, 1) }
                    thread { actor(LongHashMapTest::get, 2); actor(LongHashMapTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the map, its sections and StampedLock once, outside the model checker.
        init {
            val warm = ConcurrentLongHashMap<Int>(2, 1)
            for (i in 1..3) warm.put(i.toLong(), i)
            check(warm.get(2L) == 2 && warm.remove(1L) == 1)
        }
    }
}

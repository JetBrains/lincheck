// Apache Artemis 2.57.0 — ConcurrentLongHashMap.get returns null for a key that is present the whole time,
// when a put of another key rehashes the table between two probe steps of the get.
// One section, capacity 4, resize threshold 2: keys 1, 2 and 3 all hash to bucket 0 (probe chain 0, 1, 2);
// the third key makes put() rehash to capacity 8, where key 2 moves to bucket 0 and bucket 1 is empty.
import org.apache.activemq.artemis.utils.collections.ConcurrentLongHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLongHashMapGetDuringRehashTest {
    private val map = ConcurrentLongHashMap<Int>(2, 1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k.toLong(), v)
    @Operation fun get(k: Int): Int? = map.get(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial {
                    actor(FindingLongHashMapGetDuringRehashTest::put, 1, 1)
                    actor(FindingLongHashMapGetDuringRehashTest::put, 2, 2)
                }
                parallel {
                    thread { actor(FindingLongHashMapGetDuringRehashTest::put, 3, 3) }
                    thread { actor(FindingLongHashMapGetDuringRehashTest::get, 2) }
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

// Apache Artemis 2.57.0 — ConcurrentLongHashMap without rehashing: the optimistic reads of get() (plain
// keys[] / values[] slots, validated by StampedLock.validate) against put / overwrite / remove under the write lock.
// LongHashMapTest stops at the rehash failure of its first scenario (FindingLongHashMapGetDuringRehashTest);
// this class covers the rest. One section, expectedItems = 4: capacity 8, resize threshold 5, so three keys
// never trigger a rehash. Keys 1 and 3 share bucket 4 (key 3 probes on to bucket 5), key 2 sits in bucket 0.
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
class LongHashMapNoRehashTest {
    private val map = ConcurrentLongHashMap<Int>(4, 1)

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
            // A reader of key 3 (probing past bucket 4) while key 1 in bucket 4 is removed (slot becomes Deleted)
            // and key 3 is overwritten.
            addCustomScenario {
                initial { actor(LongHashMapNoRehashTest::put, 1, 1); actor(LongHashMapNoRehashTest::put, 3, 3) }
                parallel {
                    thread { actor(LongHashMapNoRehashTest::remove, 1); actor(LongHashMapNoRehashTest::put, 3, 2) }
                    thread { actor(LongHashMapNoRehashTest::get, 3); actor(LongHashMapNoRehashTest::get, 1) }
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
            val warm = ConcurrentLongHashMap<Int>(4, 1)
            for (i in 1..3) warm.put(i.toLong(), i)
            check(warm.get(2L) == 2 && warm.remove(1L) == 1 && warm.get(3L) == 3)
        }
    }
}

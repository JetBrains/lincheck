// Apache Ignite 2.18.0 — org.jsr166.ConcurrentLinkedHashMap (unbounded): the lock-free reader against ONE writer.
// The reduced form of LinkedHashMapTest, whose event-structure runs timed out on scenarios with two locking writers.
// get() reads the volatile segment count, the volatile table reference and then the bin with a plain array read;
// the writer stores the bin (plain) under the segment lock and then the volatile count.
// Keys 2 and 4 share segment 0, key 3 is in segment 1; the second key of segment 0 triggers a rehash.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.jsr166.ConcurrentLinkedHashMap
import org.junit.Test

class LinkedHashMapReaderTest {
    private val map = ConcurrentLinkedHashMap<Int, Int>(2, 0.75f, 2)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map[k]
    @Operation fun remove(k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // 1. Message passing across segments: a reader that sees key 3 must also see key 2.
            addCustomScenario {
                parallel {
                    thread { actor(LinkedHashMapReaderTest::put, 2, 2); actor(LinkedHashMapReaderTest::put, 3, 3) }
                    thread { actor(LinkedHashMapReaderTest::get, 3); actor(LinkedHashMapReaderTest::get, 2) }
                }
            }
            // 2. A removal (new bin chain, then the volatile count) and an overwrite against a reader of the segment:
            //    a reader that sees the overwrite must not see the removed key.
            addCustomScenario {
                initial { actor(LinkedHashMapReaderTest::put, 2, 2); actor(LinkedHashMapReaderTest::put, 4, 2) }
                parallel {
                    thread { actor(LinkedHashMapReaderTest::remove, 4); actor(LinkedHashMapReaderTest::put, 2, 3) }
                    thread { actor(LinkedHashMapReaderTest::get, 2); actor(LinkedHashMapReaderTest::get, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConcurrentLinkedHashMap<Int, Int>(2, 0.75f, 2)
            for (k in 2..4) warm.put(k, k)
            check(warm[3] == 3 && warm.remove(4) == 4 && warm[4] == null)
        }
    }
}

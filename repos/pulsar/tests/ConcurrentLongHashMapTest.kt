// Apache Pulsar 5.0.1 — ConcurrentLongHashMap: open-addressing table behind a StampedLock; the keys and
// values arrays are published together as an immutable `Table` record through a volatile field; get() reads
// the plain array slots in optimistic mode; put/remove/rehash hold the write lock.
// One section, expectedItems = 1, autoShrink, idle factor 0.5: capacity 1 -> 2 -> 4 -> 8 on the first three
// keys, and back from 8 to 4 when a remove leaves one entry.
import org.apache.pulsar.common.util.collections.ConcurrentLongHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentLongHashMapTest {
    private val map: ConcurrentLongHashMap<String> = ConcurrentLongHashMap.newBuilder<String>()
        .expectedItems(1).concurrencyLevel(1).autoShrink(true).mapIdleFactor(0.5f).build()

    @Operation fun put(k: Int, v: String): String? = map.put(k.toLong(), v)
    @Operation fun get(k: Int): String? = map.get(k.toLong())
    @Operation fun remove(k: Int): String? = map.remove(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
        }
    }
        // 1. A reader of a present key while a put of another key expands the table (capacity 2 -> 4).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentLongHashMapTest::put, 1, "a") }
                    parallel {
                        thread { actor(ConcurrentLongHashMapTest::get, 1) }
                        thread { actor(ConcurrentLongHashMapTest::put, 2, "b") }
                    }
                    post { actor(ConcurrentLongHashMapTest::get, 2) }
                }
            }
        }
        // 2. A reader of a present key while a remove of another key shrinks the table (capacity 8 -> 4);
        //    the reader's probe sequence in the old table passes the tombstone of key 1.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashMapTest::put, 1, "a")
                        actor(ConcurrentLongHashMapTest::put, 2, "b")
                        actor(ConcurrentLongHashMapTest::put, 3, "c")
                        actor(ConcurrentLongHashMapTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashMapTest::get, 3) }
                        thread { actor(ConcurrentLongHashMapTest::remove, 2) }
                    }
                    post { actor(ConcurrentLongHashMapTest::get, 3) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

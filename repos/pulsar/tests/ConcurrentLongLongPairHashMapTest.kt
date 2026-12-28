// Apache Pulsar 5.0.1 — ConcurrentLongLongPairHashMap: open-addressing table in a plain long[] (four slots per
// entry) behind a StampedLock; get() reads the four slots in optimistic mode and returns them if
// validate(stamp) succeeds; put/remove/rehash hold the write lock.
// One section and expectedItems = 1: capacity 1, grows to 2 on the first put and to 4 on the second key.
// Keys are the pairs (k, k), values the pairs (v, v), so a torn value shows up as "2:1" or "1:2".
import org.apache.pulsar.common.util.collections.ConcurrentLongLongPairHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentLongLongPairHashMapTest {
    private val map = ConcurrentLongLongPairHashMap.newBuilder().expectedItems(1).concurrencyLevel(1).build()

    @Operation fun put(k: Int, v: Int): Boolean = map.put(k.toLong(), k.toLong(), v.toLong(), v.toLong())
    @Operation fun get(k: Int): String? = map.get(k.toLong(), k.toLong())?.let { "${it.first}:${it.second}" }
    @Operation fun remove(k: Int): Boolean = map.remove(k.toLong(), k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
        }
    }
        // 1. A reader of a present key while a put of another key rehashes the table (capacity 2 -> 4):
        //    the key must be found in the old or in the new table.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentLongLongPairHashMapTest::put, 1, 1) }
                    parallel {
                        thread { actor(ConcurrentLongLongPairHashMapTest::get, 1) }
                        thread { actor(ConcurrentLongLongPairHashMapTest::put, 2, 2) }
                    }
                    post { actor(ConcurrentLongLongPairHashMapTest::get, 2) }
                }
            }
        }
        // 2. A reader of a key whose value pair is being overwritten: it must see the old pair or the new one.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentLongLongPairHashMapTest::put, 1, 1) }
                    parallel {
                        thread { actor(ConcurrentLongLongPairHashMapTest::get, 1) }
                        thread { actor(ConcurrentLongLongPairHashMapTest::put, 1, 2) }
                    }
                    post { actor(ConcurrentLongLongPairHashMapTest::get, 1) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

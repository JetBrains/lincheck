// Apache BookKeeper 4.18.2 (bookkeeper-server) — ConcurrentLongHashMap: open-addressing table behind a StampedLock
// per section; keys and values live in two arrays bundled with the capacity in an immutable
// `record Table(long[] keys, V[] values, int capacity)` published through a volatile field; get() reads the plain
// slots in optimistic mode; put/remove/rehash hold the write lock. An empty slot is a null value; a removed key
// keeps its key and gets a tombstone value (or null when the next slot is empty).
// One section, expectedItems = 1, autoShrink, idle factor 0.5: capacity 1 -> 2 -> 4 -> 8 on the keys 1, 2, 3.
// Keys 1, 2, 3 all hash to slot 0 at capacity 4; at capacity 8 the table is [2, _, _, _, 1, 3, _, _]
// (notes/hash_buckets.py).
import org.apache.bookkeeper.util.collections.ConcurrentLongHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentLongHashMapTest {
    private val map: ConcurrentLongHashMap<String> = ConcurrentLongHashMap.newBuilder<String>()
        .expectedItems(1).concurrencyLevel(1).autoShrink(true).mapIdleFactor(0.5f).build()

    @Operation fun put(k: Int, v: String): String? = map.put(k.toLong(), v)
    @Operation fun putIfAbsent(k: Int, v: String): String? = map.putIfAbsent(k.toLong(), v)
    @Operation fun get(k: Int): String? = map.get(k.toLong())
    @Operation fun remove(k: Int): String? = map.remove(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
        }
    }
        // 1. Readers of colliding keys while a put of a third colliding key expands the table (4 -> 8).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashMapTest::put, 1, "a")
                        actor(ConcurrentLongHashMapTest::put, 2, "b")
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashMapTest::put, 3, "c") }
                        thread {
                            actor(ConcurrentLongHashMapTest::get, 2)
                            actor(ConcurrentLongHashMapTest::get, 3)
                        }
                    }
                    post { actor(ConcurrentLongHashMapTest::get, 1) }
                }
            }
        }
        // 2. A reader whose probe passes the tombstone of key 1 while a remove empties slot 0 and shrinks
        //    the table (8 -> 4).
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
                        thread { actor(ConcurrentLongHashMapTest::remove, 2) }
                        thread {
                            actor(ConcurrentLongHashMapTest::get, 3)
                            actor(ConcurrentLongHashMapTest::get, 2)
                        }
                    }
                    post { actor(ConcurrentLongHashMapTest::get, 3) }
                }
            }
        }
        // 3. A tombstone in slot 0 (remove of key 1 with key 2 in slot 1) is reused by a putIfAbsent of key 3 while a
        //    reader probes past it (capacity 4, no rehash).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashMapTest::put, 1, "a")
                        actor(ConcurrentLongHashMapTest::put, 2, "b")
                        actor(ConcurrentLongHashMapTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashMapTest::putIfAbsent, 3, "c") }
                        thread {
                            actor(ConcurrentLongHashMapTest::get, 2)
                            actor(ConcurrentLongHashMapTest::get, 3)
                        }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

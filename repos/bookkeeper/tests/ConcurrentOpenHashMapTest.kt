// Apache BookKeeper 4.18.2 (bookkeeper-server) — ConcurrentOpenHashMap: open-addressing table (keys and values
// interleaved in one Object[]) behind a StampedLock per section; get() reads the plain slots in optimistic mode
// and returns them if validate(stamp) succeeds; put/remove/rehash hold the write lock.
// One section, expectedItems = 1, autoShrink, idle factor 0.5: capacity 1 -> 2 -> 4 -> 8 on the keys 1, 2, 3.
// Keys 1, 2, 3 all hash to slot 0 at capacity 4; at capacity 8 the table is [2, _, _, _, 1, 3, _, _]
// (notes/hash_buckets.py).
import org.apache.bookkeeper.util.collections.ConcurrentOpenHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentOpenHashMapTest {
    private val map: ConcurrentOpenHashMap<Int, Int> = ConcurrentOpenHashMap.newBuilder<Int, Int>()
        .expectedItems(1).concurrencyLevel(1).autoShrink(true).mapIdleFactor(0.5f).build()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(k: Int, v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun remove(k: Int): Int? = map.remove(k)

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
                        actor(ConcurrentOpenHashMapTest::put, 1, 10)
                        actor(ConcurrentOpenHashMapTest::put, 2, 20)
                    }
                    parallel {
                        thread { actor(ConcurrentOpenHashMapTest::put, 3, 30) }
                        thread {
                            actor(ConcurrentOpenHashMapTest::get, 2)
                            actor(ConcurrentOpenHashMapTest::get, 3)
                        }
                    }
                    post { actor(ConcurrentOpenHashMapTest::get, 1) }
                }
            }
        }
        // 2. A reader whose probe passes the tombstone of key 1 while a remove empties slot 0 and shrinks
        //    the table (8 -> 4).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentOpenHashMapTest::put, 1, 10)
                        actor(ConcurrentOpenHashMapTest::put, 2, 20)
                        actor(ConcurrentOpenHashMapTest::put, 3, 30)
                        actor(ConcurrentOpenHashMapTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentOpenHashMapTest::remove, 2) }
                        thread {
                            actor(ConcurrentOpenHashMapTest::get, 3)
                            actor(ConcurrentOpenHashMapTest::get, 2)
                        }
                    }
                    post { actor(ConcurrentOpenHashMapTest::get, 3) }
                }
            }
        }
        // 3. A remove leaves a tombstone in slot 0 and a putIfAbsent reuses it while a reader probes past it
        //    (capacity 4, no rehash).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentOpenHashMapTest::put, 1, 10)
                        actor(ConcurrentOpenHashMapTest::put, 2, 20)
                    }
                    parallel {
                        thread {
                            actor(ConcurrentOpenHashMapTest::remove, 1)
                            actor(ConcurrentOpenHashMapTest::putIfAbsent, 3, 30)
                        }
                        thread {
                            actor(ConcurrentOpenHashMapTest::get, 2)
                            actor(ConcurrentOpenHashMapTest::get, 3)
                        }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

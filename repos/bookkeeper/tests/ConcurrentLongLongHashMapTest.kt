// Apache BookKeeper 4.18.2 (bookkeeper-server) — ConcurrentLongLongHashMap: open-addressing long[] table (key and
// value interleaved) behind a StampedLock per section; get() reads the plain slots in optimistic mode;
// put/addAndGet/compareAndSet/remove/rehash hold the write lock. get/remove return -1 for "not present".
// One section, expectedItems = 1, autoShrink, idle factor 0.5: capacity 1 -> 2 -> 4 -> 8 on the keys 1, 2, 3.
// Keys 1, 2, 3 all hash to slot 0 at capacity 4; at capacity 8 the table is [2, _, _, _, 1, 3, _, _]
// (notes/hash_buckets.py).
import org.apache.bookkeeper.util.collections.ConcurrentLongLongHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentLongLongHashMapTest {
    private val map = ConcurrentLongLongHashMap.newBuilder()
        .expectedItems(1).concurrencyLevel(1).autoShrink(true).mapIdleFactor(0.5f).build()

    @Operation fun put(k: Int, v: Int): Long = map.put(k.toLong(), v.toLong())
    @Operation fun addAndGet(k: Int, d: Int): Long = map.addAndGet(k.toLong(), d.toLong())
    @Operation fun compareAndSet(k: Int, cur: Int, new: Int): Boolean =
        map.compareAndSet(k.toLong(), cur.toLong(), new.toLong())
    @Operation fun get(k: Int): Long = map.get(k.toLong())
    @Operation fun remove(k: Int): Long = map.remove(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
        }
    }
        // 1. Readers of colliding keys while addAndGet inserts a third colliding key and expands the table (4 -> 8).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongLongHashMapTest::put, 1, 10)
                        actor(ConcurrentLongLongHashMapTest::put, 2, 20)
                    }
                    parallel {
                        thread { actor(ConcurrentLongLongHashMapTest::addAndGet, 3, 30) }
                        thread {
                            actor(ConcurrentLongLongHashMapTest::get, 2)
                            actor(ConcurrentLongLongHashMapTest::get, 3)
                        }
                    }
                    post { actor(ConcurrentLongLongHashMapTest::get, 1) }
                }
            }
        }
        // 2. A reader whose probe passes the tombstone of key 1 while a remove empties slot 0 and shrinks
        //    the table (8 -> 4).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongLongHashMapTest::put, 1, 10)
                        actor(ConcurrentLongLongHashMapTest::put, 2, 20)
                        actor(ConcurrentLongLongHashMapTest::put, 3, 30)
                        actor(ConcurrentLongLongHashMapTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentLongLongHashMapTest::remove, 2) }
                        thread {
                            actor(ConcurrentLongLongHashMapTest::get, 3)
                            actor(ConcurrentLongLongHashMapTest::get, 2)
                        }
                    }
                    post { actor(ConcurrentLongLongHashMapTest::get, 3) }
                }
            }
        }
        // 3. A value update of one key (addAndGet, in place) against a reader that reads it twice:
        //    the reader must not see the value go backwards.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentLongLongHashMapTest::put, 1, 10) }
                    parallel {
                        thread { actor(ConcurrentLongLongHashMapTest::addAndGet, 1, 1) }
                        thread {
                            actor(ConcurrentLongLongHashMapTest::get, 1)
                            actor(ConcurrentLongLongHashMapTest::get, 1)
                        }
                    }
                    post { actor(ConcurrentLongLongHashMapTest::compareAndSet, 1, 11, 12) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

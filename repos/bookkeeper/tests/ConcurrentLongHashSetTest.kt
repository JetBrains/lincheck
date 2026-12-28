// Apache BookKeeper 4.18.2 (bookkeeper-server) — ConcurrentLongHashSet: open-addressing long[] table behind a
// StampedLock per section; contains() reads the plain slots in optimistic mode; add/remove/rehash hold the
// write lock. -1 marks an empty slot, -2 a tombstone.
// One section, expectedItems = 1, autoShrink, idle factor 0.5: capacity 1 -> 2 -> 4 -> 8 on the items 1, 2, 3.
// Items 1, 2, 3 all hash to slot 0 at capacity 4; at capacity 8 the table is [2, _, _, _, 1, 3, _, _]
// (notes/hash_buckets.py).
import org.apache.bookkeeper.util.collections.ConcurrentLongHashSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentLongHashSetTest {
    private val set = ConcurrentLongHashSet.newBuilder()
        .expectedItems(1).concurrencyLevel(1).autoShrink(true).mapIdleFactor(0.5f).build()

    @Operation fun add(x: Int): Boolean = set.add(x.toLong())
    @Operation fun remove(x: Int): Boolean = set.remove(x.toLong())
    @Operation fun contains(x: Int): Boolean = set.contains(x.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
        }
    }
        // 1. Readers of colliding items while an add of a third colliding item expands the table (4 -> 8).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashSetTest::add, 1)
                        actor(ConcurrentLongHashSetTest::add, 2)
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashSetTest::add, 3) }
                        thread {
                            actor(ConcurrentLongHashSetTest::contains, 2)
                            actor(ConcurrentLongHashSetTest::contains, 3)
                        }
                    }
                    post { actor(ConcurrentLongHashSetTest::contains, 1) }
                }
            }
        }
        // 2. A reader whose probe passes the tombstone of item 1 while a remove empties slot 0 and shrinks
        //    the table (8 -> 4).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashSetTest::add, 1)
                        actor(ConcurrentLongHashSetTest::add, 2)
                        actor(ConcurrentLongHashSetTest::add, 3)
                        actor(ConcurrentLongHashSetTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashSetTest::remove, 2) }
                        thread {
                            actor(ConcurrentLongHashSetTest::contains, 3)
                            actor(ConcurrentLongHashSetTest::contains, 2)
                        }
                    }
                    post { actor(ConcurrentLongHashSetTest::contains, 3) }
                }
            }
        }
        // 3. A tombstone in slot 0 (remove of key 1 with key 2 in slot 1) is reused by an add of key 3 while a
        //    reader probes past it (capacity 4, no rehash).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentLongHashSetTest::add, 1)
                        actor(ConcurrentLongHashSetTest::add, 2)
                        actor(ConcurrentLongHashSetTest::remove, 1)
                    }
                    parallel {
                        thread { actor(ConcurrentLongHashSetTest::add, 3) }
                        thread {
                            actor(ConcurrentLongHashSetTest::contains, 2)
                            actor(ConcurrentLongHashSetTest::contains, 3)
                        }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

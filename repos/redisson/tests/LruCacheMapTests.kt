// Redisson 4.8.0 — org.redisson.cache.LRUCacheMap (AbstractCacheMap over a ConcurrentHashMap, eviction order kept
// in org.redisson.misc.FastRemovalQueue), size limit 1, no time-to-live and no max-idle time.
// The cache implements ConcurrentMap; the tests look at what happens to the size limit and to the eviction
// bookkeeping when writers run concurrently (and, in the last class, sequentially through putIfAbsent).
// Every class uses custom scenarios only; the default sequential specification (the test class itself, run
// sequentially) is used except in the last class.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.redisson.cache.LRUCacheMap

/**
 * `put` queues its new entry for eviction before it stores the entry in the map
 * (AbstractCacheMap.java:198-199). The eviction of a concurrent `put` can take the entry out of the queue
 * in between; the entry is then stored in the map and can never be evicted again.
 */
class FindingLruOrphanedEntryTest {
    private val cache = LRUCacheMap<Int, Int>(1, 0, 0)

    @Operation fun put(k: Int, v: Int): Int? = cache.put(k, v)
    @Operation fun get(k: Int): Int? = cache.get(k)

    // Sequentially a cache of size 1 holds only the key of the last put, so the final get returns null.
    // The post part does not look at size(): entries that are still queued for eviction are gone after the
    // puts of the post part, only an entry that left the queue survives them.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
        }
    }
        // Key 1 is present and was read; it is overwritten while another thread inserts key 3.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(FindingLruOrphanedEntryTest::put, 1, 1)
                        actor(FindingLruOrphanedEntryTest::get, 1)
                    }
                    parallel {
                        thread { actor(FindingLruOrphanedEntryTest::put, 1, 9) }
                        thread { actor(FindingLruOrphanedEntryTest::put, 3, 3) }
                    }
                    post {
                        actor(FindingLruOrphanedEntryTest::put, 5, 5)
                        actor(FindingLruOrphanedEntryTest::put, 6, 6)
                        actor(FindingLruOrphanedEntryTest::get, 1)
                    }
                }
            }
        }
        // Three new keys, no reads: key 2 is inserted while another thread inserts keys 3 and 4.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(FindingLruOrphanedEntryTest::put, 2, 2) }
                        thread {
                            actor(FindingLruOrphanedEntryTest::put, 3, 3)
                            actor(FindingLruOrphanedEntryTest::put, 4, 4)
                        }
                    }
                    post {
                        actor(FindingLruOrphanedEntryTest::put, 5, 5)
                        actor(FindingLruOrphanedEntryTest::put, 6, 6)
                        actor(FindingLruOrphanedEntryTest::put, 7, 7)
                        actor(FindingLruOrphanedEntryTest::get, 2)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * `putIfAbsent` stores its new entry in the map before it queues the entry for eviction
 * (AbstractCacheMap.java:490 and 500). A `remove` of the key in between finds nothing to take out of the queue;
 * the entry is queued afterwards although it is no longer in the map, and a later eviction is spent on it.
 */
class FindingLruStaleQueueNodeTest {
    private val cache = LRUCacheMap<Int, Int>(1, 0, 0)

    @Operation fun putIfAbsent(k: Int, v: Int): Int? = cache.putIfAbsent(k, v)
    @Operation fun remove(k: Int): Int? = cache.remove(k)
    @Operation fun put(k: Int, v: Int): Int? = cache.put(k, v)
    @Operation fun get(k: Int): Int? = cache.get(k)

    // Sequentially the cache is empty or holds key 1 after the parallel part; in both cases put(3, 3)
    // evicts key 2 and the final get returns null.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruStaleQueueNodeTest::putIfAbsent, 1, 1) }
                    thread { actor(FindingLruStaleQueueNodeTest::remove, 1) }
                }
                post {
                    actor(FindingLruStaleQueueNodeTest::put, 2, 2)
                    actor(FindingLruStaleQueueNodeTest::put, 3, 3)
                    actor(FindingLruStaleQueueNodeTest::get, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** Two concurrent puts of new keys into a full cache: the size after them, and after one more put. */
class FindingLruOvershootTest {
    private val cache = LRUCacheMap<Int, Int>(1, 0, 0)

    @Operation fun put(k: Int, v: Int): Int? = cache.put(k, v)
    @Operation fun size(): Int = cache.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                initial { actor(FindingLruOvershootTest::put, 1, 1) }
                parallel {
                    thread { actor(FindingLruOvershootTest::put, 2, 2) }
                    thread { actor(FindingLruOvershootTest::put, 3, 3) }
                }
                post {
                    actor(FindingLruOvershootTest::size)
                    actor(FindingLruOvershootTest::put, 4, 4)
                    actor(FindingLruOvershootTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Single-threaded: two `putIfAbsent` calls with different keys on a cache of size 1.
 * The default specification (the test class run sequentially) cannot disagree with the library in a
 * single thread, so this class states the expected behaviour explicitly in [CacheOfOneSpec].
 */
class FindingLruPutIfAbsentNoEvictionTest {
    private val cache = LRUCacheMap<Int, Int>(1, 0, 0)

    @Operation fun putIfAbsent(k: Int, v: Int): Int? = cache.putIfAbsent(k, v)
    @Operation fun size(): Int = cache.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            sequentialSpecification = CacheOfOneSpec::class.java
            addCustomScenario {
                initial {
                    actor(FindingLruPutIfAbsentNoEvictionTest::putIfAbsent, 1, 1)
                    actor(FindingLruPutIfAbsentNoEvictionTest::putIfAbsent, 2, 2)
                }
                parallel { thread { actor(FindingLruPutIfAbsentNoEvictionTest::size) } }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** A cache limited to one entry: inserting a second key evicts the first one. */
class CacheOfOneSpec {
    private var key: Int? = null
    private var value: Int? = null

    fun putIfAbsent(k: Int, v: Int): Int? {
        if (key == k) return value
        key = k
        value = v
        return null
    }

    fun size(): Int = if (key == null) 0 else 1
}
